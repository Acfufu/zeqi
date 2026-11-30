package com.zeqi.application.scoring.service;

import com.zeqi.application.scoring.dto.ResumeModels;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 本地简历文档安全校验与文本提取器。
 * <p>
 * 特性与安全红线：
 * 1. 魔数校验：不轻信文件后缀，强制验证 PDF (%PDF-) / DOCX (ZIP + word/document.xml) / 纯文本无 NUL 字节。
 * 2. PDF 使用 PDFBox 3.0.x 提取，区分极少文字的扫描件与仍可提取的简短正文。
 * 3. DOCX 使用 JDK 原生 ZipInputStream + 禁用 XXE 的 DocumentBuilder 解析，零 poi-ooxml 依赖；
 *    带 ZIP 防炸弹（20MB / 500 条目 / 禁路径穿越）、按文档顺序提取段落/表格/文本框并跳过 mc:Fallback 重复块。
 */
@Component
public class ResumeDocumentExtractor {

    public static final long MAX_FILE_SIZE_BYTES = 10L * 1024 * 1024;
    public static final long MAX_TEXT_FILE_SIZE_BYTES = 2L * 1024 * 1024;
    public static final long MAX_DOCX_UNCOMPRESSED_BYTES = 20L * 1024 * 1024;
    public static final int MAX_DOCX_ENTRIES = 500;
    public static final int MIN_EFFECTIVE_CHARS_FOR_TEXT_PDF = 50;
    static final int MIN_USABLE_PDF_CHARS = 10;

    private static final byte[] PDF_MAGIC = {'%', 'P', 'D', 'F', '-'};
    private static final byte[] ZIP_MAGIC = {0x50, 0x4B, 0x03, 0x04};
    private static final byte[] OLE2_MAGIC = {
            (byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1
    };

    private static final Pattern ZERO_WIDTH_OR_CONTROL = Pattern.compile("[\\u200B-\\u200D\\uFEFF\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]");
    private static final Pattern EXCESS_BLANK_LINES = Pattern.compile("\\n{3,}");

    public record ExtractionResult(
            String fileExt,
            Integer pageCount,
            String extractionStatus,
            String rawText,
            int effectiveCharCount,
            List<String> warnings
    ) {}

    /**
     * 校验文件格式与魔数并提取本地清洗后的正文。
     */
    public ExtractionResult validateAndExtract(Path filePath, String originalFileName) throws IOException {
        if (filePath == null || !Files.isRegularFile(filePath)) {
            throw new IllegalArgumentException("简历文件不存在或无法读取");
        }
        long size = Files.size(filePath);
        if (size <= 0) {
            throw new IllegalArgumentException("简历文件内容为空");
        }
        if (size > MAX_FILE_SIZE_BYTES) {
            throw new IllegalArgumentException("简历文件大小不能超过 10MB");
        }

        String declaredExt = extractExtension(originalFileName);
        if ("doc".equals(declaredExt)) {
            throw new IllegalArgumentException("暂不支持旧版 .doc 格式，请在 Word/WPS 中另存为 .docx 或导出为 .pdf 后上传");
        }

        byte[] head = readHeadBytes(filePath, 16);
        if (startsWith(head, OLE2_MAGIC)) {
            throw new IllegalArgumentException("暂不支持旧版 .doc 格式，请在 Word/WPS 中另存为 .docx 或导出为 .pdf 后上传");
        }

        if (declaredExt.isEmpty()) {
            if (startsWith(head, PDF_MAGIC)) {
                declaredExt = ResumeModels.EXT_PDF;
            } else if (startsWith(head, ZIP_MAGIC)) {
                declaredExt = ResumeModels.EXT_DOCX;
            } else {
                throw new IllegalArgumentException("无法识别文件格式，请上传 .pdf、.docx、.md 或 .txt 简历文件");
            }
        }

        return switch (declaredExt) {
            case ResumeModels.EXT_PDF -> {
                if (!startsWith(head, PDF_MAGIC)) {
                    throw new IllegalArgumentException("文件内容与 PDF 格式不匹配，请上传有效的 PDF 简历文件");
                }
                yield extractPdf(filePath);
            }
            case ResumeModels.EXT_DOCX -> {
                if (!startsWith(head, ZIP_MAGIC)) {
                    throw new IllegalArgumentException("文件内容与 DOCX 格式不匹配，请上传有效的 Word (.docx) 简历文件");
                }
                yield extractDocx(filePath);
            }
            case ResumeModels.EXT_MD, ResumeModels.EXT_TXT -> extractPlainText(filePath, declaredExt, size);
            default -> throw new IllegalArgumentException("暂不支持 ." + declaredExt + " 格式，目前支持 .pdf、.docx、.md、.txt 简历文件");
        };
    }

    private ExtractionResult extractPdf(Path filePath) {
        try (PDDocument document = Loader.loadPDF(filePath.toFile())) {
            int pageCount = document.getNumberOfPages();
            if (pageCount <= 0) {
                return new ExtractionResult(
                        ResumeModels.EXT_PDF,
                        0,
                        ResumeModels.EXTRACT_FAILED,
                        "",
                        0,
                        List.of("该 PDF 不包含有效页面")
                );
            }
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);

            StringBuilder combined = new StringBuilder();
            for (int page = 1; page <= pageCount; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String pageText = stripper.getText(document);
                if (pageText != null && !pageText.isBlank()) {
                    if (combined.length() > 0) {
                        combined.append("\n\n");
                    }
                    combined.append(pageText.trim());
                }
            }

            String cleaned = cleanExtractedText(combined.toString());
            int effectiveChars = countEffectiveChars(cleaned);
            if (effectiveChars < MIN_USABLE_PDF_CHARS) {
                return new ExtractionResult(
                        ResumeModels.EXT_PDF,
                        pageCount,
                        ResumeModels.EXTRACT_SCANNED_IMAGE_ONLY,
                        cleaned,
                        effectiveChars,
                        List.of("检测到扫描件或图片型 PDF（仅提取到 " + effectiveChars + " 个有效字符），暂无法直接抽取文字；建议在 Word/WPS 或简历工具中导出文字版 PDF / DOCX 后重新上传")
                );
            }
            return new ExtractionResult(
                    ResumeModels.EXT_PDF,
                    pageCount,
                    ResumeModels.EXTRACT_OK,
                    cleaned,
                    effectiveChars,
                    effectiveChars < MIN_EFFECTIVE_CHARS_FOR_TEXT_PDF
                            ? List.of("PDF 提取到的文字较少（" + effectiveChars + " 字），请核对识别结果是否完整")
                            : Collections.emptyList()
            );
        } catch (InvalidPasswordException e) {
            throw new IllegalArgumentException("该 PDF 已加密受保护，请取消密码后重新上传");
        } catch (IOException e) {
            throw new IllegalArgumentException("无法读取该 PDF 文件，文件可能已损坏或格式异常：" + e.getMessage());
        }
    }

    private ExtractionResult extractDocx(Path filePath) throws IOException {
        byte[] documentXmlBytes = null;
        byte[] headerXmlBytes = null;
        int entryCount = 0;
        long totalUncompressed = 0L;

        try (InputStream fis = Files.newInputStream(filePath);
             ZipInputStream zis = new ZipInputStream(fis)) {
            ZipEntry entry;
            byte[] buf = new byte[8192];
            while ((entry = zis.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > MAX_DOCX_ENTRIES) {
                    throw new IllegalArgumentException("DOCX 文件内部条目超过安全上限（" + MAX_DOCX_ENTRIES + "），已拒绝解析");
                }
                String entryName = entry.getName();
                validateZipEntryName(entryName);

                String normalizedName = entryName.replace('\\', '/').toLowerCase(Locale.ROOT);
                boolean captureDoc = "word/document.xml".equals(normalizedName);
                boolean captureHeader = "word/header1.xml".equals(normalizedName);
                ByteArrayOutputStream baos = (captureDoc || captureHeader) ? new ByteArrayOutputStream() : null;

                int read;
                while ((read = zis.read(buf)) != -1) {
                    totalUncompressed += read;
                    if (totalUncompressed > MAX_DOCX_UNCOMPRESSED_BYTES) {
                        throw new IllegalArgumentException("DOCX 解压后体积超过安全上限（20MB），已拒绝解析");
                    }
                    if (baos != null) {
                        baos.write(buf, 0, read);
                    }
                }
                zis.closeEntry();
                if (captureDoc && baos != null) {
                    documentXmlBytes = baos.toByteArray();
                } else if (captureHeader && baos != null) {
                    headerXmlBytes = baos.toByteArray();
                }
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (IOException e) {
            throw new IllegalArgumentException("无法解压 DOCX 文件，文件可能已损坏：" + e.getMessage());
        }

        if (documentXmlBytes == null || documentXmlBytes.length == 0) {
            throw new IllegalArgumentException("文件不是有效的 DOCX 文档（缺少 word/document.xml）");
        }

        String bodyText = parseWordXmlToText(documentXmlBytes, true);
        if (headerXmlBytes != null && headerXmlBytes.length > 0) {
            String headerText = parseWordXmlToText(headerXmlBytes, false);
            if (!headerText.isBlank() && !bodyText.contains(headerText)) {
                bodyText = headerText + "\n" + bodyText;
            }
        }

        String cleaned = cleanExtractedText(bodyText);
        int effectiveChars = countEffectiveChars(cleaned);
        List<String> warnings = new ArrayList<>();
        if (effectiveChars == 0) {
            warnings.add("DOCX 正文中未检测到可提取文字（可能整页均为嵌入图片）");
        }
        return new ExtractionResult(
                ResumeModels.EXT_DOCX,
                null,
                effectiveChars > 0 ? ResumeModels.EXTRACT_OK : ResumeModels.EXTRACT_SCANNED_IMAGE_ONLY,
                cleaned,
                effectiveChars,
                warnings
        );
    }

    private ExtractionResult extractPlainText(Path filePath, String ext, long size) throws IOException {
        if (size > MAX_TEXT_FILE_SIZE_BYTES) {
            throw new IllegalArgumentException("纯文本 / Markdown 简历大小不能超过 2MB");
        }
        byte[] bytes = Files.readAllBytes(filePath);
        if (startsWith(bytes, PDF_MAGIC) || startsWith(bytes, ZIP_MAGIC)) {
            throw new IllegalArgumentException("文件内容为二进制文档，与 ." + ext + " 扩展名不匹配");
        }
        for (byte b : bytes) {
            if (b == 0x00) {
                throw new IllegalArgumentException("文件内容包含二进制空字节，不是有效的纯文本简历");
            }
        }

        String decoded = decodeTextWithFallback(bytes);
        String cleaned = cleanExtractedText(decoded);
        int effectiveChars = countEffectiveChars(cleaned);
        return new ExtractionResult(
                ext,
                null,
                effectiveChars > 0 ? ResumeModels.EXTRACT_OK : ResumeModels.EXTRACT_FAILED,
                cleaned,
                effectiveChars,
                effectiveChars > 0 ? Collections.emptyList() : List.of("文本简历内容为空")
        );
    }

    private static String decodeTextWithFallback(byte[] bytes) {
        int offset = 0;
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            offset = 3;
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset))
                    .toString();
        } catch (CharacterCodingException e) {
            Charset gb18030 = Charset.forName("GB18030");
            return new String(bytes, offset, bytes.length - offset, gb18030);
        }
    }

    private static String parseWordXmlToText(byte[] xmlBytes, boolean bodyOnly) {
        try {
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
            Document doc = builder.parse(new ByteArrayInputStream(xmlBytes));
            Node root = doc.getDocumentElement();
            if (root == null) {
                return "";
            }
            Node container = root;
            if (bodyOnly) {
                Node body = findFirstChildByLocalName(root, "body");
                if (body != null) {
                    container = body;
                }
            }
            List<String> lines = new ArrayList<>();
            collectBlocks(container, lines);
            return String.join("\n", lines);
        } catch (ParserConfigurationException | SAXException | IOException e) {
            throw new IllegalArgumentException("DOCX XML 包含不安全声明或格式损坏，已拒绝解析");
        }
    }

    private static void collectBlocks(Node container, List<String> outputLines) {
        NodeList children = container.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() != Node.ELEMENT_NODE) {
                continue;
            }
            String local = localName(child);
            if ("Fallback".equals(local) || "del".equals(local)) {
                continue;
            }
            switch (local) {
                case "p" -> extractParagraphBlock(child, outputLines);
                case "tbl" -> extractTableBlock(child, outputLines);
                case "txbxContent", "sdt", "sdtContent", "AlternateContent", "Choice", "body", "hdr" ->
                        collectBlocks(child, outputLines);
                default -> {
                    // 兜底：若未知包装节点内嵌套了段落或文本框，继续下钻
                    if (child.hasChildNodes()) {
                        collectBlocks(child, outputLines);
                    }
                }
            }
        }
    }

    private static void extractParagraphBlock(Node pNode, List<String> outputLines) {
        StringBuilder inlineText = new StringBuilder();
        List<Node> nestedTextboxes = new ArrayList<>();
        collectParagraphInline(pNode, inlineText, nestedTextboxes);

        String line = inlineText.toString().replaceAll("[\\t\\x0B\\f ]+", " ").trim();
        if (!line.isEmpty()) {
            outputLines.add(line);
        }
        for (Node txbx : nestedTextboxes) {
            collectBlocks(txbx, outputLines);
        }
    }

    private static void collectParagraphInline(Node node, StringBuilder sb, List<Node> nestedTextboxes) {
        NodeList children = node.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() != Node.ELEMENT_NODE) {
                continue;
            }
            String local = localName(child);
            if ("Fallback".equals(local) || "del".equals(local) || "pPr".equals(local) || "rPr".equals(local)) {
                continue;
            }
            switch (local) {
                case "t", "instrText" -> {
                    if ("t".equals(local)) {
                        String val = child.getTextContent();
                        if (val != null) {
                            sb.append(val);
                        }
                    }
                }
                case "tab" -> sb.append(' ');
                case "br", "cr" -> sb.append('\n');
                case "txbxContent" -> nestedTextboxes.add(child);
                default -> {
                    if (child.hasChildNodes()) {
                        collectParagraphInline(child, sb, nestedTextboxes);
                    }
                }
            }
        }
    }

    private static void extractTableBlock(Node tblNode, List<String> outputLines) {
        NodeList rows = tblNode.getChildNodes();
        for (int i = 0; i < rows.getLength(); i++) {
            Node row = rows.item(i);
            if (row.getNodeType() != Node.ELEMENT_NODE || !"tr".equals(localName(row))) {
                continue;
            }
            List<List<String>> cellLineGroups = new ArrayList<>();
            boolean layoutTableRow = false;

            NodeList cells = row.getChildNodes();
            for (int j = 0; j < cells.getLength(); j++) {
                Node cell = cells.item(j);
                if (cell.getNodeType() != Node.ELEMENT_NODE || !"tc".equals(localName(cell))) {
                    continue;
                }
                List<String> cellLines = new ArrayList<>();
                collectBlocks(cell, cellLines);
                if (cellLines.isEmpty()) {
                    continue;
                }
                int cellTotalLen = cellLines.stream().mapToInt(String::length).sum();
                if (cellLines.size() > 2 || cellTotalLen > 120) {
                    layoutTableRow = true;
                }
                cellLineGroups.add(cellLines);
            }

            if (cellLineGroups.isEmpty()) {
                continue;
            }

            if (layoutTableRow) {
                // 双栏/排版型大表格：逐单元格按段落输出，避免把整页简历压成一行
                for (List<String> group : cellLineGroups) {
                    outputLines.addAll(group);
                }
            } else {
                // 语义数据行（如 时间 | 公司 | 职位）：用 " | " 连接各单元格
                List<String> compactCells = new ArrayList<>();
                for (List<String> group : cellLineGroups) {
                    String joined = String.join(" ", group).trim();
                    if (!joined.isEmpty()) {
                        compactCells.add(joined);
                    }
                }
                if (!compactCells.isEmpty()) {
                    outputLines.add(String.join(" | ", compactCells));
                }
            }
        }
    }

    private static Node findFirstChildByLocalName(Node parent, String targetLocal) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() == Node.ELEMENT_NODE && targetLocal.equals(localName(child))) {
                return child;
            }
        }
        return null;
    }

    private static String localName(Node node) {
        String local = node.getLocalName();
        if (local != null && !local.isEmpty()) {
            return local;
        }
        String name = node.getNodeName();
        if (name == null) {
            return "";
        }
        int colon = name.indexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }

    private static void validateZipEntryName(String entryName) {
        if (entryName == null || entryName.isBlank()) {
            throw new IllegalArgumentException("DOCX 包含非法空路径条目");
        }
        String normalized = entryName.replace('\\', '/');
        if (normalized.startsWith("/") || normalized.contains(":") || normalized.contains("..")) {
            throw new IllegalArgumentException("DOCX 包含非法路径穿越条目，已拒绝解析");
        }
    }

    public static String cleanExtractedText(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String text = raw.replace("\r\n", "\n").replace('\r', '\n');
        text = ZERO_WIDTH_OR_CONTROL.matcher(text).replaceAll("");
        String[] lines = text.split("\n", -1);
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < lines.length; i++) {
            String trimmedRight = lines[i].replaceAll("[\\h\\u00A0\\u3000]+$", "");
            sb.append(trimmedRight);
            if (i < lines.length - 1) {
                sb.append('\n');
            }
        }
        return EXCESS_BLANK_LINES.matcher(sb.toString()).replaceAll("\n\n").trim();
    }

    public static int countEffectiveChars(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isLetterOrDigit(c) || Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN) {
                count++;
            }
        }
        return count;
    }

    private static String extractExtension(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "";
        }
        String clean = fileName.replace('\\', '/');
        int slash = clean.lastIndexOf('/');
        if (slash >= 0) {
            clean = clean.substring(slash + 1);
        }
        int dot = clean.lastIndexOf('.');
        if (dot < 0 || dot == clean.length() - 1) {
            return "";
        }
        return clean.substring(dot + 1).trim().toLowerCase(Locale.ROOT);
    }

    private static byte[] readHeadBytes(Path filePath, int count) throws IOException {
        byte[] buf = new byte[count];
        try (InputStream is = Files.newInputStream(filePath)) {
            int read = is.read(buf);
            if (read <= 0) {
                return new byte[0];
            }
            return read == count ? buf : Arrays.copyOf(buf, read);
        }
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        if (data == null || prefix == null || data.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }
}
