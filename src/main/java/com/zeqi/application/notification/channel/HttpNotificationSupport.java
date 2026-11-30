package com.zeqi.application.notification.channel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zeqi.application.notification.dto.NotificationModels.SendResult;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 多通道 HTTP 推送公共工具（严格校验协议、限定超时、提供签名与安全截断）。
 */
public final class HttpNotificationSupport {

    public static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_RESPONSE_BYTES = 64 * 1024;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    private HttpNotificationSupport() {}

    public static String str(Map<String, Object> cfg, String key) {
        if (cfg == null || key == null) return "";
        Object val = cfg.get(key);
        return val == null ? "" : String.valueOf(val).trim();
    }

    public static boolean bool(Map<String, Object> cfg, String key, boolean defaultVal) {
        if (cfg == null || !cfg.containsKey(key) || cfg.get(key) == null) return defaultVal;
        Object v = cfg.get(key);
        if (v instanceof Boolean b) return b;
        String s = String.valueOf(v).trim().toLowerCase();
        if (s.isEmpty()) return defaultVal;
        return "true".equals(s) || "1".equals(s) || "yes".equals(s);
    }

    public static int intVal(Map<String, Object> cfg, String key, int defaultVal) {
        if (cfg == null || cfg.get(key) == null) return defaultVal;
        Object v = cfg.get(key);
        if (v instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return defaultVal;
        }
    }

    public static String validateHttpUrl(String rawUrl, String fieldLabel) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "请填写 " + fieldLabel;
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            String scheme = uri.getScheme();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
                return fieldLabel + " 必须以 http:// 或 https:// 开头";
            }
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                return fieldLabel + " 格式无效，缺少主机域名";
            }
            if (uri.getRawUserInfo() != null) {
                return fieldLabel + " 不能在地址中包含用户名或密码";
            }
            return null;
        } catch (IllegalArgumentException e) {
            return fieldLabel + " 格式无效";
        }
    }

    public static HttpResponseData postJson(String url, String jsonBody, Map<String, String> extraHeaders)
            throws IOException, InterruptedException {
        String error = validateHttpUrl(url, "推送地址");
        if (error != null) throw new IOException(error);
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url.trim()))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody));
        if (extraHeaders != null) {
            for (var entry : extraHeaders.entrySet()) {
                if (entry.getKey() != null && !entry.getKey().isBlank() && entry.getValue() != null) {
                    request.header(entry.getKey().trim(), entry.getValue());
                }
            }
        }
        var exchange = CLIENT.sendAsync(request.build(), response -> new BoundedResponseBody());
        try {
            HttpResponse<byte[]> response = exchange.get(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            return new HttpResponseData(response.statusCode(), new String(response.body(), StandardCharsets.UTF_8));
        } catch (TimeoutException e) {
            exchange.cancel(true);
            throw new IOException("等待推送响应超时", e);
        } catch (InterruptedException e) {
            exchange.cancel(true);
            Thread.currentThread().interrupt();
            throw e;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException failure) throw failure;
            throw new IOException("无法读取推送响应", e.getCause());
        }
    }

    private static final class BoundedResponseBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private long size;

        @Override
        public CompletionStage<byte[]> getBody() {
            return delegate.getBody();
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            delegate.onSubscribe(subscription);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) size += buffer.remaining();
            if (size > MAX_RESPONSE_BYTES) {
                subscription.cancel();
                delegate.onError(new IOException("推送响应超过 64 KB"));
                return;
            }
            delegate.onNext(buffers);
        }

        @Override
        public void onError(Throwable failure) {
            delegate.onError(failure);
        }

        @Override
        public void onComplete() {
            delegate.onComplete();
        }
    }

    public static SendResult checkJsonAcknowledgment(
            String provider, HttpResponseData response, int successCode, String... codeFields
    ) {
        if (!response.is2xx()) return SendResult.fail(provider + " HTTP " + response.statusCode());
        try {
            JsonNode body = MAPPER.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(response.body());
            if (body != null && body.isObject()) {
                for (String field : codeFields) {
                    JsonNode value = body.get(field);
                    if (value == null) continue;
                    if (!(value.isIntegralNumber() || value.isTextual())) break;
                    int code = Integer.parseInt(value.asText());
                    return code == successCode
                            ? SendResult.ok(provider + "推送成功")
                            : SendResult.fail(provider + "返回错误码 " + code);
                }
            }
        } catch (IOException | NumberFormatException ignored) {
        }
        return SendResult.fail(provider + "响应缺少有效的 JSON 回执");
    }

    public static SendResult sendFailure(String provider, Exception failure) {
        if (failure instanceof HttpTimeoutException || "等待推送响应超时".equals(failure.getMessage())) {
            return SendResult.fail(provider + "发送超时，请检查网络连接");
        }
        if ("推送响应超过 64 KB".equals(failure.getMessage())) {
            return SendResult.fail(provider + "响应超过 64 KB，请检查推送地址");
        }
        return SendResult.fail(provider + "发送失败，请检查推送地址、凭据和网络连接");
    }

    public record HttpResponseData(int statusCode, String body) {
        public boolean is2xx() {
            return statusCode >= 200 && statusCode < 300;
        }
    }

    public static String hmacSha256Base64(String secretKey, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secretKey.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] raw = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(raw);
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 计算失败", e);
        }
    }

    public static String truncateUtf8(String text, int maxBytes) {
        if (text == null || maxBytes <= 0) return "";
        if (text.getBytes(StandardCharsets.UTF_8).length <= maxBytes) return text;
        String suffix = "\n> ...(内容较长已截断，请打开择栖查看全部)";
        int suffixBytes = suffix.getBytes(StandardCharsets.UTF_8).length;
        if (suffixBytes > maxBytes) {
            suffix = "";
            suffixBytes = 0;
        }
        int remaining = maxBytes - suffixBytes;
        int end = 0;
        while (end < text.length()) {
            int codePoint = text.codePointAt(end);
            int bytes = utf8Length(codePoint);
            if (bytes > remaining) break;
            remaining -= bytes;
            end += Character.charCount(codePoint);
        }
        return text.substring(0, end) + suffix;
    }

    private static int utf8Length(int codePoint) {
        if (codePoint <= 0x7F) return 1;
        if (codePoint <= 0x7FF) return 2;
        // 与 String.getBytes 一致，已存在的孤立代理项编码为单字节替代字符。
        if (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE) return 1;
        return Character.isBmpCodePoint(codePoint) ? 3 : 4;
    }

    public static String truncateChars(String text, int maxChars) {
        if (text == null || maxChars <= 0) return "";
        if (text.length() <= maxChars) return text;
        String suffix = "\n...(已截断，请打开择栖查看全部)";
        if (suffix.length() > maxChars) suffix = "";
        int keep = maxChars - suffix.length();
        if (keep > 0 && Character.isSurrogatePair(text.charAt(keep - 1), text.charAt(keep))) {
            keep--;
        }
        return text.substring(0, keep) + suffix;
    }

    public static String escapeHtml(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
