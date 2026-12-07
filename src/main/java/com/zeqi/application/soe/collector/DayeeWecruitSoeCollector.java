package com.zeqi.application.soe.collector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zeqi.application.scoring.platform.CanonicalJob;
import com.zeqi.application.soe.dto.SoeModels;
import com.zeqi.application.soe.dto.SoeModels.SoeConfigDto;
import com.zeqi.application.soe.dto.SoeModels.SourceItemView;
import com.zeqi.application.soe.service.SoeSourceValidator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.BooleanSupplier;

/**
 * 大易云新版（wecruit.hotjob.cn/wecruit/positionInfo/listPosition/{SU...}）纯 HTTP JSON 采集引擎。
 * 仅对接新版统一 JSON 协议，不触碰老旧异构 HTML 模板。
 */
@Slf4j
@Component
public class DayeeWecruitSoeCollector implements SoeCollector {

    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final int PAGE_SIZE = 30;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final HttpClient httpClient;

    public DayeeWecruitSoeCollector() {
        this(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(12))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
    }

    public DayeeWecruitSoeCollector(HttpClient httpClient) {
        this.httpClient = httpClient;
    }

    @Override
    public boolean supports(String engine) {
        return SoeModels.ENGINE_DAYEE_WECRUIT.equalsIgnoreCase(engine);
    }

    /**
     * 探测单个新版大易 SU 租户是否可用（自定义源保存前验证）。
     */
    public int probeTenant(String tenant) throws Exception {
        String safeTenant = SoeSourceValidator.parseAndValidateDayeeTenant(tenant);
        String url = "https://wecruit.hotjob.cn/wecruit/positionInfo/listPosition/" + safeTenant;
        String payload = "{\"curPage\":1,\"pageSize\":1,\"recruitType\":\"\"}";
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json;charset=UTF-8")
                .header("Accept", "application/json, text/plain, */*")
                .header("Origin", "https://wecruit.hotjob.cn")
                .header("Referer", "https://wecruit.hotjob.cn/" + safeTenant + "/pb/school.html")
                .header("User-Agent", USER_AGENT)
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp = SoeSourceValidator.sendPublic(httpClient, req);
        if (resp.statusCode() != 200) {
            throw new IllegalStateException("大易新版招聘接口返回 HTTP " + resp.statusCode());
        }
        PositionPage page = readPositionPage(resp.body());
        return page.total() >= 0 ? page.total() : page.items().size();
    }

    @Override
    public List<CollectedSoeItem> collect(
            SourceItemView source,
            SoeConfigDto config,
            List<String> targetCities,
            List<String> trackKeywords,
            BooleanSupplier stopRequested
    ) throws Exception {
        String tenant = SoeSourceValidator.parseAndValidateDayeeTenant(source.getTenant());
        String url = "https://wecruit.hotjob.cn/wecruit/positionInfo/listPosition/" + tenant;
        int maxJobs = config != null ? Math.max(PAGE_SIZE, config.getAtsMaxJobsPerSource()) : 200;
        int maxPages = Math.max(1, (int) Math.ceil((double) maxJobs / PAGE_SIZE));
        Set<String> allowedTypes = config != null && config.getRecruitmentTypes() != null
                ? new HashSet<>(config.getRecruitmentTypes()) : Set.of();

        Map<String, CollectedSoeItem> dedup = new LinkedHashMap<>();
        for (int page = 1; page <= maxPages; page++) {
            if (stopRequested.getAsBoolean()) break;
            if (page > 1) Thread.sleep(850L + (long) (Math.random() * 350L));

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("curPage", page);
            body.put("pageSize", PAGE_SIZE);
            body.put("recruitType", "");

            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json;charset=UTF-8")
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Origin", "https://wecruit.hotjob.cn")
                    .header("Referer", "https://wecruit.hotjob.cn/" + tenant + "/pb/school.html")
                    .header("User-Agent", USER_AGENT)
                    .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = SoeSourceValidator.sendPublic(httpClient, req);
            if (resp.statusCode() != 200) {
                throw new IllegalStateException("大易新版官网返回 HTTP " + resp.statusCode());
            }
            PositionPage rawPage = readPositionPage(resp.body());
            List<CollectedSoeItem> batch = parsePositionItems(rawPage.items(), tenant, source, allowedTypes);
            for (CollectedSoeItem item : batch) {
                dedup.putIfAbsent(item.getJobKey(), item);
                if (dedup.size() >= maxJobs) return new ArrayList<>(dedup.values());
            }
            if (rawPage.items().size() < PAGE_SIZE) break;
        }
        return new ArrayList<>(dedup.values());
    }

    public static List<CollectedSoeItem> parsePositionList(
            String json,
            String tenant,
            SourceItemView source,
            Set<String> allowedTypes
    ) throws Exception {
        return parsePositionItems(readPositionPage(json).items(), tenant, source, allowedTypes);
    }

    private static List<CollectedSoeItem> parsePositionItems(
            JsonNode list, String tenant, SourceItemView source, Set<String> allowedTypes
    ) {
        List<CollectedSoeItem> out = new ArrayList<>();
        String companyName = source != null && source.getName() != null ? source.getName() : tenant;
        String subPlatform = companyName + "官网（大易）";

        for (JsonNode node : list) {
            String postId = firstNonBlank(textOrNull(node, "postId"), textOrNull(node, "id"), textOrNull(node, "positionId"));
            String postName = firstNonBlank(textOrNull(node, "postName"), textOrNull(node, "positionName"), textOrNull(node, "title"));
            if (postId == null || postName == null) continue;

            String rawRecType = firstNonBlank(textOrNull(node, "recruitTypeName"), textOrNull(node, "recruitType"));
            String recType = mapRecruitType(rawRecType, postName);
            if (allowedTypes != null && !allowedTypes.isEmpty() && !allowedTypes.contains(recType)) {
                continue;
            }

            String workPlace = firstNonBlank(textOrNull(node, "workPlaceStr"), textOrNull(node, "workPlace"), textOrNull(node, "cityName"));
            String degree = firstNonBlank(textOrNull(node, "education"), textOrNull(node, "degreeName"));
            String exp = firstNonBlank(textOrNull(node, "workYears"), textOrNull(node, "experience"));
            String major = firstNonBlank(textOrNull(node, "major"), textOrNull(node, "majorName"));
            String salary = firstNonBlank(textOrNull(node, "salary"), textOrNull(node, "salaryRange"));
            String duty = firstNonBlank(textOrNull(node, "workContent"), textOrNull(node, "duty"), textOrNull(node, "postDesc"));
            String req = firstNonBlank(textOrNull(node, "serviceCondition"), textOrNull(node, "requirement"));
            StringBuilder desc = new StringBuilder();
            if (duty != null) desc.append("【岗位职责】\n").append(duty);
            if (req != null) {
                if (!desc.isEmpty()) desc.append("\n\n");
                desc.append("【任职要求】\n").append(req);
            }

            LocalDateTime pub = IguopinSoeCollector.parseDateTime(firstNonBlank(textOrNull(node, "publishDate"), textOrNull(node, "updateTime")));
            LocalDateTime end = IguopinSoeCollector.parseDateTime(firstNonBlank(textOrNull(node, "endDate"), textOrNull(node, "deadline")));
            String jobUrl = "https://wecruit.hotjob.cn/" + tenant + "/pb/posDetail.html?postId=" + postId;

            List<String> labels = new ArrayList<>();
            if (source != null && source.getCompanyNature() != null) labels.add(source.getCompanyNature());
            labels.add("官网直连");
            if (SoeModels.RECRUIT_CAMPUS.equals(recType)) labels.add("校招");
            else if (SoeModels.RECRUIT_INTERN.equals(recType)) labels.add("实习");
            else labels.add("社招");

            out.add(CollectedSoeItem.builder()
                    .jobKey("dayee:" + tenant + ":" + postId)
                    .sourceId(source != null ? source.getId() : "dayee_" + tenant)
                    .sourceEngine(SoeModels.ENGINE_DAYEE_WECRUIT)
                    .sourceSubPlatform(subPlatform)
                    .officialDomain("wecruit.hotjob.cn")
                    .entryType(SoeModels.ENTRY_JOB)
                    .companyName(companyName)
                    .groupName(source != null ? source.getGroupName() : null)
                    .companyNature(source != null ? source.getCompanyNature() : "央国企")
                    .companyTier(source != null && source.getCompanyTier() != null
                            ? source.getCompanyTier()
                            : IguopinSoeCollector.inferCompanyTier(companyName, source != null ? source.getCompanyNature() : ""))
                    .jobName(postName)
                    .recruitmentType(recType)
                    .salary(salary)
                    .location(workPlace)
                    .experience(exp)
                    .degree(degree)
                    .majorRequirements(major)
                    .jobDescription(desc.isEmpty() ? null : desc.toString())
                    .jobLabels(labels)
                    .jobUrl(jobUrl)
                    .industry(source != null ? source.getIndustry() : null)
                    .recruitmentStatus("在招")
                    .publishedAt(pub)
                    .deadlineAt(end)
                    .sourceType(CanonicalJob.SOURCE_SUBSCRIPTION)
                    .build());
        }
        return out;
    }

    private record PositionPage(JsonNode items, int total) {}

    private static PositionPage readPositionPage(String json) throws Exception {
        JsonNode root = MAPPER.readTree(json);
        if (root == null || !root.isObject()) throw new IllegalStateException("大易新版招聘接口返回结构异常");
        int code = root.path("code").asInt(root.hasNonNull("code") ? -1 : 0);
        if ((code != 0 && code != 200) || !root.path("success").asBoolean(true)) {
            throw new IllegalStateException("大易新版招聘接口业务错误：" + root.path("code").asText("请求未成功"));
        }
        JsonNode data = resolveDataContainer(root);
        int total = data.path("totalCount").asInt(data.path("total").asInt(-1));
        JsonNode items = resolveListNode(data);
        if (items == null && total == 0) items = MAPPER.createArrayNode();
        if (items == null) throw new IllegalStateException("大易新版招聘接口缺少岗位列表");
        return new PositionPage(items, total);
    }

    private static JsonNode resolveDataContainer(JsonNode root) {
        if (root == null) return null;
        if (root.has("data") && root.get("data").isObject()) return root.get("data");
        if (root.has("result") && root.get("result").isObject()) return root.get("result");
        return root.isObject() ? root : null;
    }

    private static JsonNode resolveListNode(JsonNode container) {
        if (container == null) return null;
        for (String key : List.of("pageData", "list", "rows", "records", "positions")) {
            if (container.has(key) && container.get(key).isArray()) {
                return container.get(key);
            }
        }
        return null;
    }

    private static String mapRecruitType(String raw, String title) {
        String s = (raw != null ? raw : "") + " " + (title != null ? title : "");
        if (s.contains("实习") || "3".equals(raw)) return SoeModels.RECRUIT_INTERN;
        if (s.contains("校招") || s.contains("校园") || s.contains("应届") || s.contains("届") || "1".equals(raw)) {
            return SoeModels.RECRUIT_CAMPUS;
        }
        return SoeModels.RECRUIT_SOCIAL;
    }

    private static String textOrNull(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) return null;
        String v = node.get(field).asText("").trim();
        return v.isEmpty() ? null : v;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v.trim();
        }
        return null;
    }
}
