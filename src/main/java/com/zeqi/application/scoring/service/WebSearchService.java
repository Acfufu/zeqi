package com.zeqi.application.scoring.service;

import com.zeqi.application.service.AiService;
import com.zeqi.application.service.ConfigService;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;

/**
 * 联网背调搜索引擎适配器（方案 A：可选配置，0-Key 优雅降级）。
 * <p>
 * 支持：
 * - BOCHA（博查搜索：中文公司/融资/裁员舆情最稳，https://api.bochaai.com/v1/web-search）
 * - TAVILY（Tavily Search：通用国际/技术生态搜索，https://api.tavily.com/search）
 * - NONE（默认：不启用联网检索，仅走本地全上下文 AI 深度评估）
 */
@Slf4j
@Service
public class WebSearchService {

    public static final String CONFIG_KEY_PROVIDER = "WEB_SEARCH_PROVIDER";
    public static final String CONFIG_KEY_API_KEY = "WEB_SEARCH_API_KEY";

    public static final String PROVIDER_NONE = "NONE";
    public static final String PROVIDER_BOCHA = "BOCHA";
    public static final String PROVIDER_TAVILY = "TAVILY";
    public static final String PROVIDER_LLM_NATIVE = "LLM_NATIVE";

    private static final String BOCHA_ENDPOINT = "https://api.bochaai.com/v1/web-search";
    private static final String TAVILY_ENDPOINT = "https://api.tavily.com/search";
    private static final int DEFAULT_TIMEOUT_SECONDS = 20;

    public record SearchHit(
            String title,
            String url,
            String snippet,
            String publishedDate,
            String sourceName,
            String query
    ) {}

    @FunctionalInterface
    public interface SearchTransport {
        List<SearchHit> execute(String provider, String apiKey, String query, int maxResults) throws Exception;
    }

    private final ConfigService configService;
    private volatile SearchTransport transport;

    @Autowired(required = false)
    private AiService aiService;

    @Autowired
    public WebSearchService(ConfigService configService) {
        this.configService = configService;
        this.transport = this::executeHttpSearch;
    }

    /** 便于单元测试注入自定义 AiService */
    public void setAiServiceForTesting(AiService aiService) {
        this.aiService = aiService;
    }

    /** 便于单元测试替换底层 HTTP 传输 */
    public void setTransportForTesting(SearchTransport transport) {
        this.transport = transport != null ? transport : this::executeHttpSearch;
    }

    public String getConfiguredProvider() {
        String raw = configService != null ? configService.getConfigValue(CONFIG_KEY_PROVIDER) : null;
        return normalizeProvider(raw);
    }

    public String getConfiguredApiKey() {
        String raw = configService != null ? configService.getConfigValue(CONFIG_KEY_API_KEY) : null;
        return raw != null ? raw.trim() : "";
    }

    public boolean isNativeLlmSearchEnabled() {
        return PROVIDER_LLM_NATIVE.equals(getConfiguredProvider());
    }

    public boolean isConfigured() {
        String provider = getConfiguredProvider();
        if (PROVIDER_LLM_NATIVE.equals(provider)) {
            return configService != null
                    && !safeTrim(configService.getConfigValue("BASE_URL")).isBlank()
                    && !safeTrim(configService.getConfigValue("API_KEY")).isBlank()
                    && !safeTrim(configService.getConfigValue("MODEL")).isBlank();
        }
        return !PROVIDER_NONE.equals(provider) && !getConfiguredApiKey().isBlank();
    }

    public List<SearchHit> search(String query, int maxResults) throws Exception {
        String provider = getConfiguredProvider();
        String apiKey = getConfiguredApiKey();
        if (PROVIDER_NONE.equals(provider) || PROVIDER_LLM_NATIVE.equals(provider) || apiKey.isBlank()) {
            return Collections.emptyList();
        }
        return searchWithCredentials(provider, apiKey, query, maxResults);
    }

    public List<SearchHit> searchWithCredentials(String provider, String apiKey, String query, int maxResults) throws Exception {
        String normalizedProvider = normalizeProvider(provider);
        if (PROVIDER_NONE.equals(normalizedProvider) || PROVIDER_LLM_NATIVE.equals(normalizedProvider)) {
            return Collections.emptyList();
        }
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("请先填写联网搜索引擎 API Key");
        }
        if (query == null || query.isBlank()) {
            return Collections.emptyList();
        }
        int limit = Math.max(1, Math.min(10, maxResults));
        List<SearchHit> rawHits = transport.execute(normalizedProvider, apiKey.trim(), query.trim(), limit);
        return deduplicateAndValidate(rawHits);
    }

    /**
     * 连通性测试（供「环境配置」页面一键校验模型原生联网 / 博查 Bocha / Tavily Key）
     */
    public Map<String, Object> testSearch(String overrideProvider, String overrideApiKey) {
        return testSearch(overrideProvider, overrideApiKey, null);
    }

    public record NativeSearchConfig(String baseUrl, String apiKey, String model, String proxy, String reasoningEffort) {}

    public Map<String, Object> testSearch(String overrideProvider, String overrideApiKey, NativeSearchConfig draft) {
        Map<String, Object> resp = new LinkedHashMap<>();
        String provider = normalizeProvider(
                overrideProvider != null && !overrideProvider.isBlank() ? overrideProvider : getConfiguredProvider()
        );
        String apiKey = (overrideApiKey != null && !overrideApiKey.isBlank())
                ? overrideApiKey.trim()
                : provider.equals(getConfiguredProvider()) ? getConfiguredApiKey() : "";

        if (PROVIDER_NONE.equals(provider)) {
            resp.put("success", false);
            resp.put("message", "当前选择的是「不启用联网搜索」，请先选择模型原生联网、博查（Bocha）或 Tavily 再测试");
            return resp;
        }
        if (PROVIDER_LLM_NATIVE.equals(provider)) {
            if (aiService == null) {
                resp.put("success", false);
                resp.put("provider", provider);
                resp.put("message", "AI 服务未初始化，无法测试模型原生联网搜索");
                return resp;
            }
            long startMs = System.currentTimeMillis();
            try {
                String systemPrompt = "请使用联网搜索简要回答用户问题，并在回复中引用公开来源。";
                String userPrompt = "请联网检索并简要说明：中国 AI 大模型招聘市场趋势（限 80 字以内）。";
                AiService.AiChatResult res;
                if (draft == null) {
                    res = aiService.sendWebSearchCompletion(systemPrompt, userPrompt, 35);
                } else {
                    if (safeTrim(draft.baseUrl()).isEmpty() || safeTrim(draft.apiKey()).isEmpty() || safeTrim(draft.model()).isEmpty()) {
                        throw new IllegalArgumentException("请先填写当前表单的大模型网关地址、API Key 和模型");
                    }
                    AiService.GatewayConfig gateway = AiService.resolveGateway(configService.getAiGatewaySettings(),
                            draft.baseUrl(), draft.apiKey(), draft.model());
                    res = aiService.sendWebSearchCompletionWithConfig(gateway.baseUrl(), gateway.apiKey(), gateway.model(),
                            draft.proxy(), draft.reasoningEffort(), systemPrompt, userPrompt, 35);
                }
                long elapsedMs = Math.max(1L, System.currentTimeMillis() - startMs);
                if (!res.webSearchApplied()) {
                    resp.put("success", false);
                    resp.put("provider", provider);
                    resp.put("elapsedMs", elapsedMs);
                    resp.put("message", "当前大模型端点未启用或不支持 Responses web_search 工具（分析时会自动安全降级为 0-Key 纯本地模式；如需外部背调可改用博查 Bocha 或 Tavily）");
                    return resp;
                }
                List<AiService.WebCitation> usable = res.citations().stream()
                        .filter(citation -> normalizeValidHttpUrl(citation.url()) != null).toList();
                if (usable.isEmpty()) {
                    resp.put("success", false);
                    resp.put("provider", provider);
                    resp.put("elapsedMs", elapsedMs);
                    resp.put("message", "原生联网返回 0 条有效网页引用，请检查当前模型与网关配置");
                    return resp;
                }
                resp.put("success", true);
                resp.put("provider", provider);
                resp.put("hitCount", usable.size());
                resp.put("elapsedMs", elapsedMs);
                String sample = usable.getFirst().title();
                resp.put("sampleTitle", sample);
                resp.put("message", String.format(
                        "模型原生联网搜索连通成功！模型 %s 返回 %d 条可溯源网页引用，耗时 %dms",
                        res.modelUsed(), usable.size(), elapsedMs
                ));
                return resp;
            } catch (Exception e) {
                resp.put("success", false);
                resp.put("provider", provider);
                resp.put("message", "模型原生联网测试失败：" + truncate(e.getMessage(), 200));
                return resp;
            }
        }
        if (apiKey.isBlank()) {
            resp.put("success", false);
            resp.put("message", "请先填写搜索引擎 API Key");
            return resp;
        }

        long startMs = System.currentTimeMillis();
        try {
            List<SearchHit> hits = searchWithCredentials(provider, apiKey, "中国科技互联网 招聘行业动态", 3);
            long elapsedMs = Math.max(1L, System.currentTimeMillis() - startMs);
            resp.put("success", true);
            resp.put("provider", provider);
            resp.put("hitCount", hits.size());
            resp.put("elapsedMs", elapsedMs);
            String sample = hits.isEmpty() ? "" : hits.get(0).title();
            resp.put("sampleTitle", sample);
            resp.put("message", String.format(
                    "%s 连通成功！返回 %d 条结果，耗时 %dms%s",
                    providerDisplayName(provider),
                    hits.size(),
                    elapsedMs,
                    sample.isBlank() ? "" : "（示例：" + truncate(sample, 28) + "）"
            ));
            return resp;
        } catch (Exception e) {
            resp.put("success", false);
            resp.put("provider", provider);
            resp.put("message", providerDisplayName(provider) + " 测试失败：" + truncate(e.getMessage(), 200));
            return resp;
        }
    }

    private List<SearchHit> executeHttpSearch(String provider, String apiKey, String query, int maxResults) throws Exception {
        if (PROVIDER_BOCHA.equals(provider)) {
            return executeBochaSearch(apiKey, query, maxResults);
        }
        if (PROVIDER_TAVILY.equals(provider)) {
            return executeTavilySearch(apiKey, query, maxResults);
        }
        throw new IllegalArgumentException("不支持的搜索引擎类型: " + provider);
    }

    private List<SearchHit> executeBochaSearch(String apiKey, String query, int maxResults) throws Exception {
        JSONObject payload = new JSONObject();
        payload.put("query", query);
        payload.put("summary", true);
        payload.put("freshness", "noLimit");
        payload.put("count", maxResults);

        // 博查位于国内，直连更稳，不强制走海外 AI 代理
        HttpClient client = buildClient(URI.create(BOCHA_ENDPOINT), false);
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(BOCHA_ENDPOINT))
                .timeout(Duration.ofSeconds(DEFAULT_TIMEOUT_SECONDS))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
                .build();

        HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new RuntimeException("HTTP " + resp.statusCode() + " - " + truncate(resp.body(), 240));
        }
        return parseBochaResponse(resp.body(), query);
    }

    private List<SearchHit> executeTavilySearch(String apiKey, String query, int maxResults) throws Exception {
        JSONObject payload = new JSONObject();
        payload.put("query", query);
        payload.put("search_depth", "basic");
        payload.put("max_results", maxResults);
        payload.put("include_answer", false);
        payload.put("include_published_date", true);

        HttpClient client = buildClient(URI.create(TAVILY_ENDPOINT), true);
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(TAVILY_ENDPOINT))
                .timeout(Duration.ofSeconds(DEFAULT_TIMEOUT_SECONDS))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
                .build();

        HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new RuntimeException("HTTP " + resp.statusCode() + " - " + truncate(resp.body(), 240));
        }
        return parseTavilyResponse(resp.body(), query);
    }

    private HttpClient buildClient(URI targetUri, boolean allowProxy) {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(12));
        if (!allowProxy || (targetUri != null && AiService.isLocalOrPrivateHost(targetUri.getHost()))) {
            return builder.build();
        }
        String proxyUrl = configService != null ? configService.getConfigValue("AI_PROXY") : null;
        if (proxyUrl == null || proxyUrl.isBlank()) {
            proxyUrl = System.getenv("AI_PROXY");
        }
        if (proxyUrl != null && !proxyUrl.isBlank()) {
            try {
                String normalized = proxyUrl.trim();
                if (!normalized.contains("://")) normalized = "http://" + normalized;
                URI proxyUri = URI.create(normalized);
                if (proxyUri.getHost() != null && proxyUri.getPort() > 0) {
                    builder.proxy(ProxySelector.of(new InetSocketAddress(proxyUri.getHost(), proxyUri.getPort())));
                }
            } catch (Exception ignore) {}
        }
        return builder.build();
    }

    /**
     * 解析博查（Bocha）Web Search JSON 响应。
     */
    public static List<SearchHit> parseBochaResponse(String rawJson, String query) {
        if (rawJson == null || rawJson.isBlank()) return Collections.emptyList();
        JSONObject root = new JSONObject(rawJson);
        int code = root.optInt("code", 200);
        if (code != 200 && code != 0) {
            String msg = root.optString("msg", root.optString("message", "博查接口返回错误 code=" + code));
            throw new RuntimeException(msg);
        }
        JSONObject data = root.optJSONObject("data");
        JSONObject webPages = data != null ? data.optJSONObject("webPages") : root.optJSONObject("webPages");
        JSONArray values = webPages != null ? webPages.optJSONArray("value") : null;
        if (values == null) return Collections.emptyList();

        List<SearchHit> hits = new ArrayList<>();
        for (int i = 0; i < values.length(); i++) {
            JSONObject item = values.optJSONObject(i);
            if (item == null) continue;
            String url = normalizeValidHttpUrl(item.optString("url", ""));
            if (url == null) continue;
            String title = cleanText(item.optString("name", item.optString("title", "")));
            String snippet = cleanText(firstNonBlank(item.optString("summary", ""), item.optString("snippet", "")));
            String date = cleanDate(item.optString("datePublished", ""));
            String source = cleanText(item.optString("siteName", extractDomain(url)));
            hits.add(new SearchHit(
                    title.isBlank() ? source : title,
                    url,
                    truncate(snippet, 360),
                    date,
                    source,
                    query
            ));
        }
        return hits;
    }

    /**
     * 解析 Tavily Search JSON 响应。
     */
    public static List<SearchHit> parseTavilyResponse(String rawJson, String query) {
        if (rawJson == null || rawJson.isBlank()) return Collections.emptyList();
        JSONObject root = new JSONObject(rawJson);
        JSONArray results = root.optJSONArray("results");
        if (results == null) return Collections.emptyList();

        List<SearchHit> hits = new ArrayList<>();
        for (int i = 0; i < results.length(); i++) {
            JSONObject item = results.optJSONObject(i);
            if (item == null) continue;
            String url = normalizeValidHttpUrl(item.optString("url", ""));
            if (url == null) continue;
            String title = cleanText(item.optString("title", ""));
            String snippet = cleanText(firstNonBlank(item.optString("content", ""), item.optString("raw_content", "")));
            String date = cleanDate(item.optString("published_date", ""));
            String source = extractDomain(url);
            hits.add(new SearchHit(
                    title.isBlank() ? source : title,
                    url,
                    truncate(snippet, 360),
                    date,
                    source,
                    query
            ));
        }
        return hits;
    }

    public static List<SearchHit> deduplicateAndValidate(List<SearchHit> hits) {
        if (hits == null || hits.isEmpty()) return Collections.emptyList();
        Map<String, SearchHit> byUrl = new LinkedHashMap<>();
        for (SearchHit hit : hits) {
            if (hit == null) continue;
            String url = normalizeValidHttpUrl(hit.url());
            if (url == null) continue;
            byUrl.putIfAbsent(url, new SearchHit(
                    hit.title(),
                    url,
                    hit.snippet(),
                    hit.publishedDate(),
                    hit.sourceName(),
                    hit.query()
            ));
        }
        return new ArrayList<>(byUrl.values());
    }

    public static String normalizeValidHttpUrl(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String trimmed = raw.trim();
        while (trimmed.endsWith(")") || trimmed.endsWith("]") || trimmed.endsWith(",") || trimmed.endsWith("。")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        }
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
                return null;
            }
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                return null;
            }
            return uri.toString();
        } catch (Exception e) {
            return null;
        }
    }

    public static String normalizeProvider(String raw) {
        if (raw == null || raw.isBlank()) return PROVIDER_NONE;
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (PROVIDER_BOCHA.equals(upper)) return PROVIDER_BOCHA;
        if (PROVIDER_TAVILY.equals(upper)) return PROVIDER_TAVILY;
        if (PROVIDER_LLM_NATIVE.equals(upper)) return PROVIDER_LLM_NATIVE;
        return PROVIDER_NONE;
    }

    public static String providerDisplayName(String provider) {
        return switch (normalizeProvider(provider)) {
            case PROVIDER_BOCHA -> "博查搜索 (Bocha)";
            case PROVIDER_TAVILY -> "Tavily Search";
            case PROVIDER_LLM_NATIVE -> "模型原生联网";
            default -> "未启用";
        };
    }

    private static String safeTrim(String s) {
        return s == null ? "" : s.trim();
    }

    private static String extractDomain(String url) {
        try {
            String host = URI.create(url).getHost();
            if (host == null) return "";
            return host.startsWith("www.") ? host.substring(4) : host;
        } catch (Exception e) {
            return "";
        }
    }

    private static String cleanText(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").trim();
    }

    private static String cleanDate(String s) {
        if (s == null || s.isBlank()) return "";
        String t = s.trim();
        try {
            if (t.matches("\\d{4}-\\d{2}-\\d{2}(?:[T ].*)?")) {
                return LocalDate.parse(t.substring(0, 10)).toString();
            }
            return ZonedDateTime.parse(t, DateTimeFormatter.RFC_1123_DATE_TIME).toLocalDate().toString();
        } catch (DateTimeParseException e) {
            return "";
        }
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        return b != null ? b : "";
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) return "";
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "...";
    }
}
