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
 * 北森招聘云（*.zhiye.com/api/Jobad/GetJobAdPageList）通用纯 HTTP 采集引擎。
 * 1 套代码配置化覆盖全部使用北森的央企、国企、银行、券商与保险官网。
 */
@Slf4j
@Component
public class BeisenZhiyeSoeCollector implements SoeCollector {

    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final int PAGE_SIZE = 50;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final HttpClient httpClient;

    public BeisenZhiyeSoeCollector() {
        this(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(12))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
    }

    public BeisenZhiyeSoeCollector(HttpClient httpClient) {
        this.httpClient = httpClient;
    }

    @Override
    public boolean supports(String engine) {
        return SoeModels.ENGINE_BEISEN_ZHIYE.equalsIgnoreCase(engine);
    }

    /**
     * 探测单个北森租户是否可用（自定义源保存前与体检使用，仅请求 1 条）。
     */
    public int probeTenant(String tenant) throws Exception {
        String safeTenant = SoeSourceValidator.parseAndValidateBeisenTenant(tenant);
        String apiUrl = "https://" + safeTenant + ".zhiye.com/api/Jobad/GetJobAdPageList";
        String body = "{\"PageIndex\":0,\"PageSize\":1,\"KeyWords\":\"\",\"SpecialType\":0,\"PortalId\":\"\"}";
        HttpRequest req = HttpRequest.newBuilder(URI.create(apiUrl))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json;charset=UTF-8")
                .header("Accept", "application/json, text/plain, */*")
                .header("User-Agent", USER_AGENT)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp = SoeSourceValidator.sendPublic(httpClient, req);
        if (resp.statusCode() != 200) {
            throw new IllegalStateException("北森官网探测返回 HTTP " + resp.statusCode());
        }
        JsonNode root = MAPPER.readTree(resp.body());
        if (root.path("Code").asInt(-1) != 200) {
            throw new IllegalStateException("北森官网返回异常状态: " + root.path("Message").asText("unknown"));
        }
        return root.path("Count").asInt(0);
    }

    @Override
    public List<CollectedSoeItem> collect(
            SourceItemView source,
            SoeConfigDto config,
            List<String> targetCities,
            List<String> trackKeywords,
            BooleanSupplier stopRequested
    ) throws Exception {
        String tenant = SoeSourceValidator.parseAndValidateBeisenTenant(source.getTenant());
        String apiUrl = "https://" + tenant + ".zhiye.com/api/Jobad/GetJobAdPageList";
        int maxJobs = config != null ? Math.max(PAGE_SIZE, config.getAtsMaxJobsPerSource()) : 200;
        int maxPages = Math.max(1, (int) Math.ceil((double) maxJobs / PAGE_SIZE));
        Set<String> allowedRecruitTypes = config != null && config.getRecruitmentTypes() != null
                ? new HashSet<>(config.getRecruitmentTypes()) : Set.of();

        Map<String, CollectedSoeItem> dedup = new LinkedHashMap<>();
        for (int page = 0; page < maxPages; page++) {
            if (stopRequested.getAsBoolean()) break;
            if (page > 0) Thread.sleep(800L + (long) (Math.random() * 400L));

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("PageIndex", page);
            payload.put("PageSize", PAGE_SIZE);
            payload.put("KeyWords", "");
            payload.put("SpecialType", 0);
            payload.put("PortalId", "");

            HttpRequest req = HttpRequest.newBuilder(URI.create(apiUrl))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json;charset=UTF-8")
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Origin", "https://" + tenant + ".zhiye.com")
                    .header("Referer", "https://" + tenant + ".zhiye.com/")
                    .header("User-Agent", USER_AGENT)
                    .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(payload), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> resp = SoeSourceValidator.sendPublic(httpClient, req);
            if (resp.statusCode() != 200) {
                throw new IllegalStateException("北森官网 " + tenant + ".zhiye.com 返回 HTTP " + resp.statusCode());
            }
            List<CollectedSoeItem> batch = parsePageResponse(resp.body(), tenant, source, allowedRecruitTypes);
            JsonNode root = MAPPER.readTree(resp.body());
            int rawCount = root.path("Data").isArray() ? root.path("Data").size() : 0;
            for (CollectedSoeItem item : batch) {
                dedup.putIfAbsent(item.getJobKey(), item);
                if (dedup.size() >= maxJobs) return new ArrayList<>(dedup.values());
            }
            if (rawCount < PAGE_SIZE) break;
        }
        return new ArrayList<>(dedup.values());
    }

    public static List<CollectedSoeItem> parsePageResponse(
            String json,
            String tenant,
            SourceItemView source,
            Set<String> allowedRecruitTypes
    ) throws Exception {
        JsonNode root = MAPPER.readTree(json);
        if (root.path("Code").asInt(-1) != 200) {
            throw new IllegalStateException("北森接口错误: " + root.path("Message").asText("unknown"));
        }
        JsonNode data = root.path("Data");
        if (!data.isArray()) return List.of();

        List<CollectedSoeItem> out = new ArrayList<>();
        String companyName = source != null && source.getName() != null ? source.getName() : tenant;
        String domain = tenant + ".zhiye.com";
        String subPlatform = companyName + "官网";

        for (JsonNode node : data) {
            String jobAdId = textOrNull(node, "JobAdId");
            String guid = textOrNull(node, "Id");
            String stableId = jobAdId != null ? jobAdId : guid;
            String jobName = textOrNull(node, "JobAdName");
            if (stableId == null || jobName == null) continue;

            String recType = inferRecruitmentType(textOrNull(node, "CategoryId"), textOrNull(node, "Kind"), jobName);
            if (allowedRecruitTypes != null && !allowedRecruitTypes.isEmpty() && !allowedRecruitTypes.contains(recType)) {
                continue;
            }

            String duty = textOrNull(node, "Duty");
            String req = textOrNull(node, "Require");
            StringBuilder desc = new StringBuilder();
            if (duty != null) desc.append("【岗位职责】\n").append(duty);
            if (req != null) {
                if (!desc.isEmpty()) desc.append("\n\n");
                desc.append("【任职要求】\n").append(req);
            }

            String loc = joinArray(node.path("LocNames"));
            if (loc == null) loc = textOrNull(node, "DetailAddress");
            if (loc == null && source != null && source.getProvince() != null && !"全国".equals(source.getProvince())) {
                loc = source.getProvince();
            }

            LocalDateTime postDate = IguopinSoeCollector.parseDateTime(textOrNull(node, "PostDate"));
            LocalDateTime changeDate = IguopinSoeCollector.parseDateTime(textOrNull(node, "ChangeDate"));
            LocalDateTime endTime = IguopinSoeCollector.parseDateTime(textOrNull(node, "EndTime"));

            String jobUrl = jobAdId != null
                    ? "https://" + domain + "/zpdetail/" + jobAdId
                    : "https://" + domain + "/";

            List<String> labels = new ArrayList<>();
            if (source != null && source.getCompanyNature() != null) labels.add(source.getCompanyNature());
            labels.add("官网直连");
            if (SoeModels.RECRUIT_CAMPUS.equals(recType)) labels.add("校招");
            else if (SoeModels.RECRUIT_INTERN.equals(recType)) labels.add("实习");
            else labels.add("社招");

            out.add(CollectedSoeItem.builder()
                    .jobKey("beisen:" + tenant + ":" + stableId)
                    .sourceId(source != null ? source.getId() : "beisen_" + tenant)
                    .sourceEngine(SoeModels.ENGINE_BEISEN_ZHIYE)
                    .sourceSubPlatform(subPlatform)
                    .officialDomain(domain)
                    .entryType(SoeModels.ENTRY_JOB)
                    .companyName(companyName)
                    .groupName(source != null ? source.getGroupName() : null)
                    .companyNature(source != null ? source.getCompanyNature() : "央国企")
                    .companyTier(source != null && source.getCompanyTier() != null
                            ? source.getCompanyTier()
                            : IguopinSoeCollector.inferCompanyTier(companyName, source != null ? source.getCompanyNature() : ""))
                    .jobName(jobName)
                    .recruitmentType(recType)
                    .salary(textOrNull(node, "Salary"))
                    .location(loc)
                    .experience(textOrNull(node, "YearsOfWorking"))
                    .degree(textOrNull(node, "Degree"))
                    .jobDescription(desc.isEmpty() ? null : desc.toString())
                    .jobLabels(labels)
                    .jobUrl(jobUrl)
                    .industry(source != null ? source.getIndustry() : null)
                    .companyAddress(textOrNull(node, "DetailAddress"))
                    .recruitmentStatus("在招")
                    .publishedAt(postDate != null ? postDate : changeDate)
                    .deadlineAt(endTime)
                    .sourceType(CanonicalJob.SOURCE_SUBSCRIPTION)
                    .build());
        }
        return out;
    }

    private static String inferRecruitmentType(String categoryId, String kind, String jobName) {
        String s = (kind != null ? kind : "") + " " + (jobName != null ? jobName : "");
        if (s.contains("实习")) return SoeModels.RECRUIT_INTERN;
        if ("2".equals(categoryId) || s.contains("校招") || s.contains("届") || s.contains("应届") || s.contains("管培")) {
            return SoeModels.RECRUIT_CAMPUS;
        }
        return SoeModels.RECRUIT_SOCIAL;
    }

    private static String joinArray(JsonNode arr) {
        if (!arr.isArray()) return null;
        List<String> out = new ArrayList<>();
        for (JsonNode n : arr) {
            String s = n.asText("").trim();
            if (!s.isEmpty() && !out.contains(s)) out.add(s);
        }
        return out.isEmpty() ? null : String.join("、", out);
    }

    private static String textOrNull(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) return null;
        String v = node.get(field).asText("").trim();
        return v.isEmpty() ? null : v;
    }
}
