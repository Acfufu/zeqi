package com.zeqi.application.soe.service;

import com.zeqi.application.scoring.platform.CanonicalJob;
import com.zeqi.application.soe.collector.HtmlNoticeAndRssCollector;
import com.zeqi.application.soe.collector.SoeCollector.CollectedSoeItem;
import com.zeqi.application.soe.dto.SoeModels;
import com.zeqi.application.soe.dto.SoeModels.ExtractedSoeRowDto;
import com.zeqi.application.soe.dto.SoeModels.TableImportResultDto;
import com.zeqi.application.soe.entity.SoeJobEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 央国企外部只读招聘表（CSV / XLSX）本地原生解析与批量导入服务。
 * <p>
 * 严格遵循工程红线：
 * 1. 禁止引入 poi-ooxml 等重量级依赖，完全使用 JDK 21 原生 ZipInputStream + 禁用 XXE 的 DOM 解析 .xlsx / .docx 表格；
 * 2. 内置 ZIP 炸弹防护（单文件 ≤ 10MB、解压总字节 ≤ 20MB、条目数 ≤ 500、禁止路径穿越）；
 * 3. 智能识别表头（跳过上方 1~10 行标题/填表说明行），导入后自动运行 0-Key 外包排雷与规则打分。
 */
@Service
@RequiredArgsConstructor
public class SoeTableImportService {

    public static final long MAX_UPLOAD_BYTES = 10L * 1024 * 1024;
    public static final long MAX_ZIP_UNCOMPRESSED_BYTES = 20L * 1024 * 1024;
    public static final int MAX_ZIP_ENTRIES = 500;
    public static final int MAX_PARSED_ROWS = 2000;

    private static final byte[] ZIP_MAGIC = {0x50, 0x4B, 0x03, 0x04};
    private static final byte[] OLE2_MAGIC = {
            (byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1
    };

    private static final Pattern CELL_REF_COL = Pattern.compile("^([A-Z]+)");
    private static final Pattern DATE_PATTERN = Pattern.compile("(20\\d{2})[-/.年](\\d{1,2})[-/.月](\\d{1,2})");
    private static final Pattern DEADLINE_TIME = Pattern.compile("[日Tt\\s(（]*(\\d{1,2})[:：时](\\d{1,2})(?:[:：分](\\d{1,2}))?");
    private static final Pattern TABLE_NOTE = Pattern.compile("^([^：:]+)[：:]\\s*(.+)$");
    private static final Pattern EXCEL_SERIAL_DATE = Pattern.compile("^(4[4-9]\\d{3}|5\\d{4})(?:\\.\\d+)?$");

    private final SoeCollectionService collectionService;

    public record ParsedTable(List<ExtractedSoeRowDto> rows, List<String> warnings) {}

    /**
     * 导入外部只读招聘表（CSV / XLSX）至 soe_data，自动去重、排雷并触发 0-Key 规则评分。
     */
    public TableImportResultDto importTableFile(byte[] fileBytes, String originalFilename, String customSourceName) throws Exception {
        ParsedTable parsed = parseSpreadsheetFile(fileBytes, originalFilename);
        String sourceLabel = (customSourceName != null && !customSourceName.isBlank())
                ? customSourceName.trim()
                : stripExtension(originalFilename != null ? originalFilename : "外部招聘表");

        List<CollectedSoeItem> items = new ArrayList<>();
        List<String> samples = new ArrayList<>();
        int skipped = 0;

        for (ExtractedSoeRowDto row : parsed.rows()) {
            CollectedSoeItem item = toCollectedItem(row, sourceLabel, null, null, SoeModels.ENGINE_FILE_IMPORT);
            if (item == null) {
                skipped++;
                continue;
            }
            items.add(item);
            if (samples.size() < 5) {
                samples.add((item.getCompanyName() != null ? item.getCompanyName() + " · " : "") + item.getJobName());
            }
        }

        int newCount = 0;
        int updatedCount = 0;
        if (!items.isEmpty() && collectionService != null) {
            SoeCollectionService.UpsertOutcome outcome = collectionService.importJobs(items);
            newCount = outcome.newIds().size();
            updatedCount = Math.max(0, items.size() - newCount);
        }

        return TableImportResultDto.builder()
                .sourceName(sourceLabel)
                .totalRows(parsed.rows().size())
                .importedNewCount(newCount)
                .updatedExistingCount(updatedCount)
                .skippedRowCount(skipped)
                .warnings(parsed.warnings())
                .sampleTitles(samples)
                .build();
    }

    /**
     * 解析 CSV / XLSX 文件为标准化央国企岗位预览行（供外部表格导入与公告附件按简历筛岗共用）。
     */
    public static ParsedTable parseSpreadsheetFile(byte[] fileBytes, String originalFilename) throws Exception {
        if (fileBytes == null || fileBytes.length == 0) {
            throw new IllegalArgumentException("上传文件为空，请选择有效的 .xlsx 或 .csv 文件");
        }
        if (fileBytes.length > MAX_UPLOAD_BYTES) {
            throw new IllegalArgumentException("文件体积不能超过 10MB");
        }
        if (startsWith(fileBytes, OLE2_MAGIC)) {
            throw new IllegalArgumentException("暂不支持旧版 .xls 二进制表格，请在 Excel 或 WPS 中「另存为 .xlsx 或 .csv」后再上传");
        }

        String ext = extractExt(originalFilename);
        String fallbackCompany = stripExtension(originalFilename != null ? originalFilename : "");
        if ("xlsx".equals(ext) || startsWith(fileBytes, ZIP_MAGIC)) {
            return parseXlsx(fileBytes, fallbackCompany);
        } else if ("csv".equals(ext) || "tsv".equals(ext) || "txt".equals(ext)) {
            return mapGridToRows(parseCsvGrid(decodeTextWithFallback(fileBytes)), fallbackCompany);
        }
        throw new IllegalArgumentException("暂不支持 ." + ext + " 表格格式，请上传 .xlsx 或 .csv 文件");
    }

    /**
     * 使用 JDK 21 原生 ZIP + XML 解析 Word (.docx) 中的全部表格 `<w:tbl>` 为岗位行。
     */
    public static ParsedTable parseDocxTables(byte[] fileBytes, String fallbackCompany) throws Exception {
        if (fileBytes == null || fileBytes.length == 0) {
            return new ParsedTable(List.of(), List.of("DOCX 文件为空"));
        }
        if (fileBytes.length > MAX_UPLOAD_BYTES) {
            throw new IllegalArgumentException("DOCX 文件体积不能超过 10MB");
        }
        if (startsWith(fileBytes, OLE2_MAGIC)) {
            throw new IllegalArgumentException("暂不支持旧版 .doc 格式，请在 Word 或 WPS 中「另存为 .docx」后再上传");
        }
        if (!startsWith(fileBytes, ZIP_MAGIC)) {
            throw new IllegalArgumentException("文件不是有效的 DOCX 文档");
        }

        Map<String, byte[]> entries = readZipEntriesSafely(fileBytes, Set.of("word/document.xml"));
        byte[] docXml = entries.get("word/document.xml");
        if (docXml == null || docXml.length == 0) {
            return new ParsedTable(List.of(), List.of("DOCX 缺少正文 document.xml"));
        }

        Document doc = parseXmlSafely(docXml);
        NodeList tables = doc.getElementsByTagNameNS("*", "tbl");
        if (tables.getLength() == 0) {
            tables = doc.getElementsByTagName("w:tbl");
        }

        List<ExtractedSoeRowDto> allRows = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        for (int t = 0; t < tables.getLength(); t++) {
            if (!(tables.item(t) instanceof Element tbl)) continue;
            List<List<String>> grid = new ArrayList<>();
            NodeList trs = tbl.getElementsByTagNameNS("*", "tr");
            if (trs.getLength() == 0) trs = tbl.getElementsByTagName("w:tr");
            for (int r = 0; r < trs.getLength(); r++) {
                if (!(trs.item(r) instanceof Element tr)) continue;
                // 只读取当前表格的直接子行，避免嵌套表重复
                if (tr.getParentNode() != tbl) continue;
                List<String> cells = new ArrayList<>();
                NodeList children = tr.getChildNodes();
                for (int c = 0; c < children.getLength(); c++) {
                    Node cn = children.item(c);
                    if (cn instanceof Element cel && ("tc".equals(cn.getLocalName()) || "w:tc".equals(cn.getNodeName()))) {
                        cells.add(extractWordCellText(cel));
                    }
                }
                if (cells.stream().anyMatch(s -> !s.isBlank())) {
                    grid.add(cells);
                }
            }
            if (grid.size() >= 2) {
                ParsedTable pt = mapGridToRows(grid, fallbackCompany);
                allRows.addAll(pt.rows());
            }
        }
        // 重新编号
        for (int i = 0; i < allRows.size(); i++) {
            allRows.get(i).setRowIndex(i + 1);
        }
        return new ParsedTable(allRows, warnings);
    }

    /**
     * 将通用二维网格（来自 XLSX / CSV / DOCX 表格 / HTML 表格）自动识别表头并映射为标准化岗位行。
     */
    public static ParsedTable mapGridToRows(List<List<String>> grid, String defaultCompanyOrSource) {
        if (grid == null || grid.isEmpty()) {
            return new ParsedTable(List.of(), List.of("未在文件中检测到有效表格数据"));
        }

        List<String> warnings = new ArrayList<>();
        int headerIdx = detectHeaderRowIndex(grid);
        if (headerIdx < 0) {
            warnings.add("未识别到标准岗位表头（如「岗位名称 / 招聘单位 / 学历 / 专业」），已尝试按默认列顺序读取");
            headerIdx = 0;
        }

        List<String> headerRow = grid.get(headerIdx);
        Map<String, Integer> colMap = buildColumnMap(headerRow);
        if (!colMap.containsKey("jobName") && !colMap.containsKey("companyName")) {
            // 兜底：若第 1/2 列有文字则按常见顺序回退
            if (headerRow.size() >= 2) {
                colMap.putIfAbsent("companyName", 0);
                colMap.putIfAbsent("jobName", 1);
            } else {
                return new ParsedTable(List.of(), List.of("表格列数过少且无法识别岗位名称列，请确认表头包含「岗位名称」或「职位」"));
            }
        }

        List<ExtractedSoeRowDto> rows = new ArrayList<>();
        String lastCompany = null;
        int rowNo = 0;

        for (int i = headerIdx + 1; i < grid.size() && rows.size() < MAX_PARSED_ROWS; i++) {
            List<String> cells = grid.get(i);
            if (cells == null || cells.stream().allMatch(s -> s == null || s.isBlank())) continue;

            String company = cellAt(cells, colMap.get("companyName"));
            String jobName = cellAt(cells, colMap.get("jobName"));
            // 央国企附件表格常见合并单元格：同一单位多岗位时下方行单位列为空，沿用上一行单位名
            if ((company == null || company.isBlank()) && lastCompany != null && jobName != null && !jobName.isBlank()) {
                company = lastCompany;
            }
            if (company != null && !company.isBlank()) {
                lastCompany = company;
            }
            if ((jobName == null || jobName.isBlank()) && (company == null || company.isBlank())) continue;
            // 跳过合计/总计/备注尾行
            if (isSummaryFooterRow(company, jobName)) continue;

            String finalCompany = (company != null && !company.isBlank())
                    ? company
                    : (defaultCompanyOrSource != null && !defaultCompanyOrSource.isBlank() ? defaultCompanyOrSource : "公开招聘单位");
            String finalJobName = (jobName != null && !jobName.isBlank()) ? jobName : finalCompany + " 招聘岗位";

            String location = cellAt(cells, colMap.get("location"));
            String degree = cellAt(cells, colMap.get("degree"));
            String major = cellAt(cells, colMap.get("major"));
            String exp = cellAt(cells, colMap.get("experience"));
            String salary = cellAt(cells, colMap.get("salary"));
            String headCount = cellAt(cells, colMap.get("headCount"));
            String deadline = normalizeDeadlineCell(cellAt(cells, colMap.get("deadline")));
            String jobUrl = cellAt(cells, colMap.get("jobUrl"));
            String recTypeRaw = cellAt(cells, colMap.get("recruitType"));
            String notes = collectExtraNotes(cells, colMap, headerRow);

            String recType = inferRecruitType(recTypeRaw, finalJobName, notes);
            List<String> riskFlags = SoeRiskTagDetector.detect(finalJobName, notes, null);

            rowNo++;
            rows.add(ExtractedSoeRowDto.builder()
                    .rowIndex(rowNo)
                    .positionCode(cellAt(cells, colMap.get("positionCode")))
                    .companyName(finalCompany)
                    .jobName(finalJobName)
                    .location(blankToNull(location))
                    .degree(blankToNull(degree))
                    .majorRequirements(blankToNull(major))
                    .experience(blankToNull(exp))
                    .salary(blankToNull(salary))
                    .headCount(blankToNull(headCount))
                    .deadlineText(blankToNull(deadline))
                    .jobUrl(sanitizeHttpUrlOrNull(jobUrl))
                    .recruitmentType(recType)
                    .notes(blankToNull(notes))
                    .riskFlags(riskFlags)
                    .build());
        }

        if (grid.size() - headerIdx - 1 > MAX_PARSED_ROWS) {
            warnings.add("表格行数超过单次上限（" + MAX_PARSED_ROWS + " 行），已截取前 " + MAX_PARSED_ROWS + " 行");
        }
        return new ParsedTable(rows, warnings);
    }

    /**
     * 将标准化提取行转换为可写入 soe_data 的 CollectedSoeItem。
     */
    public static CollectedSoeItem toCollectedItem(
            ExtractedSoeRowDto row,
            String sourceLabel,
            String fallbackNoticeUrl,
            String fallbackDomain,
            String sourceEngine
    ) {
        if (row == null || row.getJobName() == null || row.getJobName().isBlank()) return null;
        String company = (row.getCompanyName() != null && !row.getCompanyName().isBlank())
                ? row.getCompanyName().trim() : sourceLabel;
        String jobName = row.getJobName().trim();
        String url = sanitizeHttpUrlOrNull(row.getJobUrl());
        if (url == null) url = sanitizeHttpUrlOrNull(fallbackNoticeUrl);
        if (url == null) url = "";

        String domain = fallbackDomain != null ? fallbackDomain : "";
        if (!url.isBlank()) {
            try {
                String h = URI.create(url).getHost();
                if (h != null && !h.isBlank()) domain = h;
            } catch (Exception ignored) {}
        }

        String dedupSeed = company + "|" + jobName + "|" + safe(row.getLocation()) + "|" + url;
        String legacyKey = "import:" + HtmlNoticeAndRssCollector.sha256Short(dedupSeed);
        String positionCode = safe(row.getPositionCode());
        String major = importIdentityText(row.getMajorRequirements());
        String qualifier = !positionCode.isEmpty() ? "|code:" + importIdentityText(positionCode)
                : (!major.isEmpty() ? "|major:" + major : "");
        String jobKey = qualifier.isEmpty() ? legacyKey : "import:" + HtmlNoticeAndRssCollector.sha256Short(dedupSeed + qualifier);

        StringBuilder desc = new StringBuilder();
        if (!positionCode.isEmpty()) desc.append("岗位代码：").append(positionCode).append('\n');
        if (row.getMajorRequirements() != null && !row.getMajorRequirements().isBlank()) {
            desc.append("【专业要求】").append(row.getMajorRequirements().trim()).append('\n');
        }
        if (row.getHeadCount() != null && !row.getHeadCount().isBlank()) {
            desc.append("【招聘人数】").append(row.getHeadCount().trim()).append('\n');
        }
        if (row.getNotes() != null && !row.getNotes().isBlank()) {
            desc.append("【岗位要求与说明】\n").append(row.getNotes().trim());
        }
        if (desc.isEmpty()) {
            desc.append("来自「").append(sourceLabel).append("」导入的央国企岗位。");
        }

        List<String> labels = new ArrayList<>();
        labels.add("表格/附件拆岗");
        if (row.getRecruitmentType() != null) {
            if (SoeModels.RECRUIT_CAMPUS.equals(row.getRecruitmentType())) labels.add("校招");
            else if (SoeModels.RECRUIT_SOCIAL.equals(row.getRecruitmentType())) labels.add("社招");
            else if (SoeModels.RECRUIT_INTERN.equals(row.getRecruitmentType())) labels.add("实习");
        }
        if (row.getMajorRequirements() != null && row.getMajorRequirements().contains("不限")) {
            labels.add("专业不限");
        }

        return CollectedSoeItem.builder()
                .jobKey(jobKey)
                .legacyImportKey(qualifier.isEmpty() ? null : legacyKey)
                .positionCode(positionCode)
                .sourceId("file_import")
                .sourceEngine(sourceEngine != null ? sourceEngine : SoeModels.ENGINE_FILE_IMPORT)
                .sourceSubPlatform(sourceLabel)
                .officialDomain(domain)
                .entryType(SoeModels.ENTRY_JOB)
                .companyName(company)
                .companyNature("国企/公开导入")
                .companyTier(SoeModels.TIER_OTHER)
                .jobName(jobName)
                .recruitmentType(row.getRecruitmentType() != null ? row.getRecruitmentType() : SoeModels.RECRUIT_GENERAL)
                .salary(row.getSalary())
                .location(row.getLocation())
                .experience(row.getExperience())
                .degree(row.getDegree())
                .majorRequirements(row.getMajorRequirements())
                .jobDescription(desc.toString())
                .jobLabels(labels)
                .jobUrl(url)
                .recruitmentStatus("在招")
                .deadlineAt(parseDeadlineDateTime(row.getDeadlineText()))
                .sourceType(CanonicalJob.SOURCE_SUBSCRIPTION)
                .build();
    }

    // ==================== 原生 XLSX 解析（JDK 21 ZIP + XXE 防护 XML） ====================

    static boolean matchesLegacyImport(SoeJobEntity existing, CollectedSoeItem item) {
        String code = importIdentityText(item.getPositionCode());
        if (code.isEmpty()) {
            return importIdentityText(existing.getMajorRequirements()).equals(importIdentityText(item.getMajorRequirements()));
        }
        return safe(existing.getJobDescription()).lines()
                .map(line -> TABLE_NOTE.matcher(line.trim()))
                .anyMatch(line -> line.matches() && isPositionCodeHeader(line.group(1))
                        && code.equals(importIdentityText(line.group(2))));
    }

    private static String importIdentityText(String value) {
        return safe(value).toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
    }

    private static ParsedTable parseXlsx(byte[] bytes, String fallbackCompany) throws Exception {
        Map<String, byte[]> entries = readZipEntriesSafely(bytes, null);
        List<String> sharedStrings = new ArrayList<>();
        byte[] ssXml = entries.get("xl/sharedStrings.xml");
        if (ssXml != null && ssXml.length > 0) {
            sharedStrings = parseSharedStrings(ssXml);
        }
        Set<String> timeStyles = readXlsxTimeStyles(entries.get("xl/styles.xml"));

        List<String> sheetNames = entries.keySet().stream()
                .filter(k -> k.startsWith("xl/worksheets/sheet") && k.endsWith(".xml"))
                .sorted(Comparator.comparingInt(String::length).thenComparing(Comparator.naturalOrder()))
                .toList();

        if (sheetNames.isEmpty()) {
            throw new IllegalArgumentException("文件不是有效的 XLSX 表格（缺少工作表 xml）");
        }

        List<ExtractedSoeRowDto> rows = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<List<String>> firstNonEmpty = List.of();
        for (String name : sheetNames) {
            List<List<String>> grid = parseWorksheetXml(entries.get(name), sharedStrings, timeStyles);
            if (firstNonEmpty.isEmpty() && !grid.isEmpty()) firstNonEmpty = grid;
            int header = detectHeaderRowIndex(grid);
            if (header < 0 || !buildColumnMap(grid.get(header)).containsKey("jobName")) continue;
            ParsedTable table = mapGridToRows(grid, fallbackCompany);
            warnings.addAll(table.warnings());
            int remaining = MAX_PARSED_ROWS - rows.size();
            for (ExtractedSoeRowDto row : table.rows().stream().limit(remaining).toList()) {
                row.setRowIndex(rows.size() + 1);
                rows.add(row);
            }
            if (table.rows().size() > remaining) {
                warnings.add("工作簿岗位超过单次导入上限（" + MAX_PARSED_ROWS + " 行），请拆分文件后导入其余岗位");
                break;
            }
        }
        return rows.isEmpty() ? mapGridToRows(firstNonEmpty, fallbackCompany) : new ParsedTable(rows, warnings);
    }

    private static List<String> parseSharedStrings(byte[] xmlBytes) throws Exception {
        Document doc = parseXmlSafely(xmlBytes);
        NodeList sis = doc.getElementsByTagName("si");
        if (sis.getLength() == 0) sis = doc.getElementsByTagNameNS("*", "si");
        List<String> out = new ArrayList<>(sis.getLength());
        for (int i = 0; i < sis.getLength(); i++) {
            Node si = sis.item(i);
            StringBuilder sb = new StringBuilder();
            collectTextNodesByLocalName(si, "t", sb);
            out.add(sb.toString().trim());
        }
        return out;
    }

    private static Set<String> readXlsxTimeStyles(byte[] xml) throws Exception {
        if (xml == null) return Set.of();
        Document styles = parseXmlSafely(xml);
        Set<String> timeFormats = new HashSet<>(List.of("18", "19", "20", "21", "22", "45", "46", "47"));
        NodeList numberFormats = styles.getElementsByTagNameNS("*", "numFmt");
        for (int i = 0; i < numberFormats.getLength(); i++) {
            Element format = (Element) numberFormats.item(i);
            String code = format.getAttribute("formatCode").toLowerCase(Locale.ROOT).replaceAll("\"[^\"]*\"", "");
            if (code.contains("h") || code.contains("s")) timeFormats.add(format.getAttribute("numFmtId"));
        }
        Set<String> timeStyles = new HashSet<>();
        if (styles.getElementsByTagNameNS("*", "cellXfs").item(0) instanceof Element cellFormats) {
            NodeList formats = cellFormats.getElementsByTagNameNS("*", "xf");
            for (int i = 0; i < formats.getLength(); i++) {
                if (timeFormats.contains(((Element) formats.item(i)).getAttribute("numFmtId"))) {
                    timeStyles.add(Integer.toString(i));
                }
            }
        }
        return timeStyles;
    }

    private static List<List<String>> parseWorksheetXml(
            byte[] xmlBytes, List<String> sharedStrings, Set<String> timeStyles
    ) throws Exception {
        Document doc = parseXmlSafely(xmlBytes);
        NodeList rowNodes = doc.getElementsByTagName("row");
        if (rowNodes.getLength() == 0) rowNodes = doc.getElementsByTagNameNS("*", "row");

        List<List<String>> grid = new ArrayList<>();
        for (int r = 0; r < rowNodes.getLength() && grid.size() < MAX_PARSED_ROWS + 15; r++) {
            if (!(rowNodes.item(r) instanceof Element rowEl)) continue;
            Map<Integer, String> rowCells = new TreeMap<>();
            int maxCol = -1;
            int fallbackCol = 0;

            NodeList children = rowEl.getChildNodes();
            for (int c = 0; c < children.getLength(); c++) {
                if (!(children.item(c) instanceof Element cell)) continue;
                String local = cell.getLocalName() != null ? cell.getLocalName() : cell.getNodeName();
                if (!"c".equals(local)) continue;

                String ref = cell.getAttribute("r");
                int colIdx = parseColumnIndex(ref, fallbackCol);
                fallbackCol = colIdx + 1;
                if (colIdx > 60) continue; // 防畸形超宽列

                String type = cell.getAttribute("t");
                String val = extractCellValue(cell, type, sharedStrings);
                if ((type.isEmpty() || "n".equals(type)) && timeStyles.contains(cell.getAttribute("s"))
                        && EXCEL_SERIAL_DATE.matcher(val).matches()) {
                    val = formatExcelDeadline(Double.parseDouble(val), true);
                }
                if (!val.isBlank()) {
                    rowCells.put(colIdx, val);
                    if (colIdx > maxCol) maxCol = colIdx;
                }
            }
            if (maxCol >= 0) {
                List<String> line = new ArrayList<>(maxCol + 1);
                for (int k = 0; k <= maxCol; k++) {
                    line.add(rowCells.getOrDefault(k, ""));
                }
                grid.add(line);
            }
        }
        return grid;
    }

    private static String extractCellValue(Element cell, String type, List<String> sharedStrings) {
        if ("inlineStr".equals(type)) {
            StringBuilder sb = new StringBuilder();
            collectTextNodesByLocalName(cell, "t", sb);
            return cleanCellText(sb.toString());
        }
        String rawV = firstChildText(cell, "v");
        if (rawV == null) return "";
        if ("s".equals(type)) {
            try {
                int idx = Integer.parseInt(rawV.trim());
                if (idx >= 0 && idx < sharedStrings.size()) {
                    return cleanCellText(sharedStrings.get(idx));
                }
            } catch (NumberFormatException ignored) {}
            return "";
        }
        if ("b".equals(type)) {
            return "1".equals(rawV.trim()) ? "是" : "否";
        }
        return cleanCellText(rawV);
    }

    private static int parseColumnIndex(String cellRef, int fallback) {
        if (cellRef == null || cellRef.isBlank()) return fallback;
        Matcher m = CELL_REF_COL.matcher(cellRef.trim().toUpperCase(Locale.ROOT));
        if (!m.find()) return fallback;
        String letters = m.group(1);
        int idx = 0;
        for (int i = 0; i < letters.length(); i++) {
            idx = idx * 26 + (letters.charAt(i) - 'A' + 1);
        }
        return Math.max(0, idx - 1);
    }

    // ==================== 原生 RFC-4180 CSV 解析 ====================

    static List<List<String>> parseCsvGrid(String text) {
        if (text == null || text.isBlank()) return List.of();
        List<List<String>> rows = new ArrayList<>();
        List<String> currentRow = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean inQuotes = false;
        char delimiter = detectDelimiter(text);

        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    cell.append(ch);
                }
            } else {
                if (ch == '"') {
                    inQuotes = true;
                } else if (ch == delimiter) {
                    currentRow.add(cleanCellText(cell.toString()));
                    cell.setLength(0);
                } else if (ch == '\r' || ch == '\n') {
                    if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                        i++;
                    }
                    currentRow.add(cleanCellText(cell.toString()));
                    cell.setLength(0);
                    if (currentRow.stream().anyMatch(s -> !s.isBlank())) {
                        rows.add(currentRow);
                        if (rows.size() >= MAX_PARSED_ROWS + 15) break;
                    }
                    currentRow = new ArrayList<>();
                } else {
                    cell.append(ch);
                }
            }
        }
        if (cell.length() > 0 || !currentRow.isEmpty()) {
            currentRow.add(cleanCellText(cell.toString()));
            if (currentRow.stream().anyMatch(s -> !s.isBlank())) {
                rows.add(currentRow);
            }
        }
        return rows;
    }

    private static char detectDelimiter(String text) {
        int nl = text.indexOf('\n');
        String firstLine = nl > 0 ? text.substring(0, nl) : text;
        long commas = firstLine.chars().filter(c -> c == ',').count();
        long tabs = firstLine.chars().filter(c -> c == '\t').count();
        return tabs > commas ? '\t' : ',';
    }

    // ==================== 智能表头探测与字段映射 ====================

    private static int detectHeaderRowIndex(List<List<String>> grid) {
        int limit = Math.min(grid.size(), 10);
        int bestIdx = -1;
        int bestScore = 0;
        for (int i = 0; i < limit; i++) {
            Map<String, Integer> map = buildColumnMap(grid.get(i));
            int score = map.size();
            if (map.containsKey("jobName")) score += 2;
            if (map.containsKey("companyName")) score += 1;
            if (score > bestScore && score >= 2) {
                bestScore = score;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private static Map<String, Integer> buildColumnMap(List<String> header) {
        Map<String, Integer> map = new LinkedHashMap<>();
        if (header == null) return map;
        for (int i = 0; i < header.size(); i++) {
            String h = header.get(i) == null ? "" : header.get(i).replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
            if (h.isEmpty()) continue;

            if (isPositionCodeHeader(h)) {
                map.putIfAbsent("positionCode", i);
            } else if (!map.containsKey("jobName") && containsAny(h, "岗位名称", "招聘岗位", "职位名称", "招聘职位", "岗位", "职位", "工种", "jobname", "position")) {
                map.put("jobName", i);
            } else if (!map.containsKey("companyName") && containsAny(h, "用人单位", "招聘单位", "单位名称", "公司名称", "所属单位", "企业名称", "单位", "公司", "企业", "集团", "机构", "company")) {
                map.put("companyName", i);
            } else if (!map.containsKey("location") && containsAny(h, "工作地点", "工作地", "工作城市", "地点", "城市", "地区", "区域", "省份", "location", "city")) {
                map.put("location", i);
            } else if (!map.containsKey("degree") && containsAny(h, "学历要求", "最低学历", "学历学位", "学历", "学位", "文化程度", "degree", "education")) {
                map.put("degree", i);
            } else if (!map.containsKey("major") && containsAny(h, "专业要求", "所学专业", "专业方向", "学科专业", "专业", "major")) {
                map.put("major", i);
            } else if (!map.containsKey("experience") && containsAny(h, "工作年限", "工作经验", "经验要求", "经验", "年限", "experience")) {
                map.put("experience", i);
            } else if (!map.containsKey("salary") && containsAny(h, "薪资", "薪酬", "月薪", "年薪", "待遇", "工资", "salary")) {
                map.put("salary", i);
            } else if (!map.containsKey("headCount") && containsAny(h, "招聘人数", "拟聘人数", "计划人数", "人数", "名额", "headcount")) {
                map.put("headCount", i);
            } else if (!map.containsKey("deadline") && containsAny(h, "截止时间", "截止日期", "报名截止", "截止", "deadline")) {
                map.put("deadline", i);
            } else if (!map.containsKey("jobUrl") && containsAny(h, "网申链接", "报名链接", "岗位链接", "链接", "网址", "官网", "url")) {
                map.put("jobUrl", i);
            } else if (!map.containsKey("recruitType") && containsAny(h, "招聘类型", "招聘类别", "校招", "社招", "类别")) {
                map.put("recruitType", i);
            } else if (!map.containsKey("notes") && containsAny(h, "任职要求", "岗位职责", "资格条件", "其他条件", "报考条件", "条件", "要求", "备注", "说明")) {
                map.put("notes", i);
            }
        }
        return map;
    }

    private static boolean isPositionCodeHeader(String header) {
        return containsAny(importIdentityText(header), "岗位代码", "岗位编号", "职位代码", "职位编号", "招考代码", "jobcode", "positioncode");
    }

    private static String collectExtraNotes(List<String> cells, Map<String, Integer> colMap, List<String> headerRow) {
        StringBuilder sb = new StringBuilder();
        Integer notesIdx = colMap.get("notes");
        if (notesIdx != null) {
            String v = cellAt(cells, notesIdx);
            if (v != null && !v.isBlank()) sb.append(v);
        }
        Set<Integer> used = new HashSet<>(colMap.values());
        for (int i = 0; i < cells.size(); i++) {
            if (used.contains(i)) continue;
            String val = cellAt(cells, i);
            if (val == null || val.isBlank()) continue;
            String label = i < headerRow.size() ? cleanCellText(headerRow.get(i)) : "";
            if (label.contains("序号") || label.equalsIgnoreCase("no") || label.equalsIgnoreCase("id")) continue;
            if (!sb.isEmpty()) sb.append('\n');
            if (!label.isBlank()) sb.append(label).append("：").append(val);
            else sb.append(val);
        }
        return sb.toString().trim();
    }

    // ==================== 安全 ZIP & XML 工具 ====================

    static Map<String, byte[]> readZipEntriesSafely(byte[] zipBytes, Set<String> onlyNames) throws IOException {
        Map<String, byte[]> result = new LinkedHashMap<>();
        long totalUncompressed = 0L;
        int entryCount = 0;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw new IllegalArgumentException("压缩文档条目数过多（超过 " + MAX_ZIP_ENTRIES + " 项），已拒绝解析");
                }
                String name = entry.getName().replace('\\', '/');
                if (name.contains("..") || name.startsWith("/")) {
                    throw new IllegalArgumentException("压缩文档包含非法路径，已拒绝解析");
                }
                if (entry.isDirectory()) continue;

                boolean keep = (onlyNames == null)
                         ? (name.equals("xl/sharedStrings.xml") || name.equals("xl/styles.xml")
                                || (name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml")))
                        : onlyNames.contains(name);

                ByteArrayOutputStream baos = keep ? new ByteArrayOutputStream() : null;
                byte[] buf = new byte[4096];
                int n;
                while ((n = zis.read(buf)) > 0) {
                    totalUncompressed += n;
                    if (totalUncompressed > MAX_ZIP_UNCOMPRESSED_BYTES) {
                        throw new IllegalArgumentException("文档解压后体积超过 20MB 安全上限，已拒绝解析");
                    }
                    if (baos != null) baos.write(buf, 0, n);
                }
                if (baos != null) {
                    result.put(name, baos.toByteArray());
                }
            }
        }
        return result;
    }

    static Document parseXmlSafely(byte[] xmlBytes) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
        dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        dbf.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        dbf.setXIncludeAware(false);
        dbf.setExpandEntityReferences(false);
        DocumentBuilder builder = dbf.newDocumentBuilder();
        return builder.parse(new ByteArrayInputStream(xmlBytes));
    }

    private static String extractWordCellText(Element tc) {
        StringBuilder sb = new StringBuilder();
        NodeList ps = tc.getElementsByTagNameNS("*", "p");
        if (ps.getLength() == 0) ps = tc.getElementsByTagName("w:p");
        for (int i = 0; i < ps.getLength(); i++) {
            StringBuilder line = new StringBuilder();
            collectTextNodesByLocalName(ps.item(i), "t", line);
            String s = line.toString().trim();
            if (!s.isEmpty()) {
                if (!sb.isEmpty()) sb.append(' ');
                sb.append(s);
            }
        }
        return cleanCellText(sb.toString());
    }

    private static void collectTextNodesByLocalName(Node node, String targetLocal, StringBuilder out) {
        if (node == null) return;
        String local = node.getLocalName() != null ? node.getLocalName() : node.getNodeName();
        if (targetLocal.equals(local) || ("w:" + targetLocal).equals(local)) {
            String txt = node.getTextContent();
            if (txt != null) out.append(txt);
            return;
        }
        NodeList children = node.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            collectTextNodesByLocalName(children.item(i), targetLocal, out);
        }
    }

    private static String firstChildText(Element parent, String localName) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n instanceof Element el) {
                String ln = el.getLocalName() != null ? el.getLocalName() : el.getNodeName();
                if (localName.equals(ln)) return el.getTextContent();
            }
        }
        return null;
    }

    // ==================== 字段清洗工具 ====================

    static String normalizeDeadlineCell(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String s = raw.trim();
        if (EXCEL_SERIAL_DATE.matcher(s).matches()) {
            try {
                return formatExcelDeadline(Double.parseDouble(s), false);
            } catch (Exception ignored) {}
        }
        return s;
    }

    private static String formatExcelDeadline(double serial, boolean timeStyle) {
        long days = (long) Math.floor(serial);
        LocalDate date = LocalDate.of(1899, 12, 30).plusDays(days);
        if (timeStyle || serial != days) {
            return date.atStartOfDay().plusSeconds(Math.round((serial - days) * 86400))
                    .format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        }
        return date.format(DateTimeFormatter.ISO_LOCAL_DATE);
    }

    static LocalDateTime parseDeadlineDateTime(String raw) {
        String normalized = normalizeDeadlineCell(raw);
        if (normalized == null) return null;
        Matcher m = DATE_PATTERN.matcher(normalized);
        if (m.find()) {
            try {
                LocalDate date = LocalDate.of(
                        Integer.parseInt(m.group(1)),
                        Integer.parseInt(m.group(2)),
                        Integer.parseInt(m.group(3))
                );
                Matcher time = DEADLINE_TIME.matcher(normalized).region(m.end(), normalized.length());
                if (time.lookingAt()) {
                    return date.atTime(Integer.parseInt(time.group(1)), Integer.parseInt(time.group(2)),
                            time.group(3) != null ? Integer.parseInt(time.group(3)) : 0);
                }
                return date.atTime(23, 59, 59);
            } catch (Exception ignored) {}
        }
        return null;
    }

    static String inferRecruitType(String rawType, String jobName, String notes) {
        String explicit = safe(rawType).toUpperCase(Locale.ROOT);
        if (SoeModels.RECRUIT_CAMPUS.equals(explicit) || SoeModels.RECRUIT_SOCIAL.equals(explicit)
                || SoeModels.RECRUIT_INTERN.equals(explicit)) return explicit;
        String combined = safe(rawType) + " " + safe(jobName) + " " + safe(notes);
        if (combined.contains("实习")) return SoeModels.RECRUIT_INTERN;
        if (combined.contains("校招") || combined.contains("校园") || combined.contains("应届") || combined.contains("届毕业生")) {
            return SoeModels.RECRUIT_CAMPUS;
        }
        if (combined.contains("社招") || combined.contains("社会招聘")) {
            return SoeModels.RECRUIT_SOCIAL;
        }
        return SoeModels.RECRUIT_GENERAL;
    }

    private static boolean isSummaryFooterRow(String company, String jobName) {
        String combined = (safe(company) + safe(jobName)).trim();
        return combined.equals("合计") || combined.equals("总计") || combined.startsWith("注：")
                || combined.startsWith("备注：") || combined.startsWith("填表说明");
    }

    private static String cellAt(List<String> cells, Integer idx) {
        if (cells == null || idx == null || idx < 0 || idx >= cells.size()) return null;
        return blankToNull(cells.get(idx));
    }

    private static String sanitizeHttpUrlOrNull(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String s = raw.trim();
        if (s.startsWith("http://") || s.startsWith("https://")) {
            try {
                SoeSourceValidator.validatePublicHttpUrl(s, false);
                return s;
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    private static String cleanCellText(String s) {
        if (s == null) return "";
        return s.replace('\u00A0', ' ').replaceAll("[\\r\\n]+", " ").replaceAll("\\s{2,}", " ").trim();
    }

    private static String decodeTextWithFallback(byte[] bytes) {
        int offset = 0;
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            offset = 3;
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset))
                    .toString();
        } catch (CharacterCodingException e) {
            return new String(bytes, offset, bytes.length - offset, Charset.forName("GB18030"));
        }
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String n : needles) {
            if (haystack.contains(n)) return true;
        }
        return false;
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        if (data == null || data.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) return false;
        }
        return true;
    }

    private static String extractExt(String filename) {
        if (filename == null) return "";
        int dot = filename.lastIndexOf('.');
        return dot >= 0 && dot + 1 < filename.length()
                ? filename.substring(dot + 1).trim().toLowerCase(Locale.ROOT)
                : "";
    }

    private static String stripExtension(String filename) {
        if (filename == null || filename.isBlank()) return "外部招聘表";
        int dot = filename.lastIndexOf('.');
        return dot > 0 ? filename.substring(0, dot).trim() : filename.trim();
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
