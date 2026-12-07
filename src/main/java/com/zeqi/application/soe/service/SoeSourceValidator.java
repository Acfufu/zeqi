package com.zeqi.application.soe.service;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 央国企自定义数据源与远程目录 URL 严格安全校验器（防 SSRF / 任意内网探测）。
 */
public final class SoeSourceValidator {

    private static final int MAX_REDIRECTS = 5;
    private static final Pattern BEISEN_TENANT_PATTERN = Pattern.compile("^[a-zA-Z0-9-]{2,40}$");
    private static final Pattern BEISEN_URL_PATTERN = Pattern.compile("^https?://([a-zA-Z0-9-]{2,40})\\.zhiye\\.com(?:/.*)?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern DAYEE_TENANT_PATTERN = Pattern.compile("^SU[0-9a-fA-F]{16,32}$");
    private static final Pattern DAYEE_URL_PATTERN = Pattern.compile("^https?://wecruit\\.hotjob\\.cn/(?:wecruit/positionInfo/listPosition/)?(SU[0-9a-fA-F]{16,32})(?:/.*|\\?.*)?$", Pattern.CASE_INSENSITIVE);

    private SoeSourceValidator() {}

    /**
     * 解析并校验北森租户名（支持直接输入 tenant 如 "genertec" 或完整域名 "https://genertec.zhiye.com"）。
     */
    public static String parseAndValidateBeisenTenant(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("请输入北森招聘官网域名或租户前缀，例如 genertec.zhiye.com");
        }
        String s = raw.trim();
        if (s.toLowerCase(Locale.ROOT).startsWith("http://") || s.toLowerCase(Locale.ROOT).startsWith("https://")) {
            Matcher m = BEISEN_URL_PATTERN.matcher(s);
            if (!m.matches()) {
                throw new IllegalArgumentException("北森自定义源仅支持标准 https://{租户}.zhiye.com 域名");
            }
            s = m.group(1);
        } else if (s.toLowerCase(Locale.ROOT).endsWith(".zhiye.com")) {
            s = s.substring(0, s.length() - ".zhiye.com".length());
        }
        s = s.toLowerCase(Locale.ROOT);
        if (!BEISEN_TENANT_PATTERN.matcher(s).matches() || s.startsWith("-") || s.endsWith("-")) {
            throw new IllegalArgumentException("北森租户名格式非法（仅允许 2-40 位字母、数字或连字符）");
        }
        return s;
    }

    /**
     * 解析并校验大易新版 wecruit 租户 ID（支持直接输入 SU6... 或完整 wecruit.hotjob.cn 链接）。
     */
    public static String parseAndValidateDayeeTenant(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("请输入大易新版招聘链接（wecruit.hotjob.cn/SU6...）或 SU 租户 ID");
        }
        String s = raw.trim();
        if (s.toLowerCase(Locale.ROOT).startsWith("http://") || s.toLowerCase(Locale.ROOT).startsWith("https://")) {
            Matcher m = DAYEE_URL_PATTERN.matcher(s);
            if (!m.matches()) {
                throw new IllegalArgumentException("大易自定义源仅支持新版 https://wecruit.hotjob.cn/SU... 链接");
            }
            s = m.group(1);
        }
        if (!DAYEE_TENANT_PATTERN.matcher(s).matches()) {
            throw new IllegalArgumentException("大易租户 ID 格式非法（应以 SU 开头加 16-32 位十六进制字符）");
        }
        return s;
    }

    /**
     * 校验公开 RSS/Atom 或远程目录 URL，严格拦截非 HTTP(S) 协议、环回地址、内网地址与云元数据地址。
     */
    public static URI validatePublicHttpUrl(String rawUrl, boolean requireHttps) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("URL 不能为空");
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException("URL 格式非法: " + rawUrl);
        }
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        if (requireHttps ? !"https".equals(scheme) : (!"http".equals(scheme) && !"https".equals(scheme))) {
            throw new IllegalArgumentException(requireHttps ? "仅允许安全的 HTTPS 地址" : "仅允许 HTTP/HTTPS 公开网址");
        }
        if (uri.getUserInfo() != null) {
            throw new IllegalArgumentException("不允许携带 URL 认证信息");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("URL 缺少有效域名");
        }
        String lowerHost = host.toLowerCase(Locale.ROOT).replaceFirst("\\.$", "");
        if (lowerHost.equals("localhost")
                || lowerHost.endsWith(".localhost")
                || lowerHost.endsWith(".local")
                || lowerHost.endsWith(".internal")
                || lowerHost.equals("metadata.google.internal")
                || !lowerHost.contains(".")) {
            throw new IllegalArgumentException("禁止访问本机或内网域名: " + host);
        }
        if (isPrivateOrReservedLiteralIp(lowerHost)) {
            throw new IllegalArgumentException("禁止访问本机或保留网段 IP: " + host);
        }
        return uri;
    }

    /**
     * 发起真实网络请求前检查域名当前解析出的地址。
     */
    public static void assertResolvedPublicAddresses(URI uri) {
        try {
            InetAddress[] addresses = InetAddress.getAllByName(uri.getHost());
            if (addresses == null || addresses.length == 0) {
                throw new IllegalArgumentException("域名无法解析: " + uri.getHost());
            }
            for (InetAddress addr : addresses) {
                if (addr.isAnyLocalAddress()
                        || addr.isLoopbackAddress()
                        || addr.isLinkLocalAddress()
                        || addr.isSiteLocalAddress()
                        || addr.isMulticastAddress()
                        || isPrivateOrReservedLiteralIp(addr.getHostAddress())) {
                    throw new IllegalArgumentException("目标域名解析到内网或保留地址，已拒绝访问");
                }
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("域名解析失败: " + uri.getHost());
        }
    }

    public static HttpResponse<String> sendPublic(HttpClient client, HttpRequest request)
            throws IOException, InterruptedException {
        boolean https = "https".equalsIgnoreCase(request.uri().getScheme());
        for (int redirects = 0; ; redirects++) {
            URI uri = validatePublicHttpUrl(request.uri().toString(), https);
            assertResolvedPublicAddresses(uri);
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308) {
                return response;
            }
            if (redirects >= MAX_REDIRECTS) {
                throw new IOException("公开数据源重定向次数过多");
            }
            String location = response.headers().firstValue("Location")
                    .orElseThrow(() -> new IOException("公开数据源重定向缺少目标地址"));
            URI next = uri.resolve(location);
            boolean switchToGet = status == 303 && !"HEAD".equals(request.method())
                    || (status == 301 || status == 302) && "POST".equals(request.method());
            if (!switchToGet && request.bodyPublisher().isPresent()
                    && (!uri.getHost().equalsIgnoreCase(next.getHost()) || uri.getPort() != next.getPort())) {
                throw new IOException("公开数据源请求正文不能重定向至其他站点");
            }
            HttpRequest.Builder redirected = HttpRequest.newBuilder(request, (name, value) ->
                    !name.equalsIgnoreCase("Authorization") && !name.equalsIgnoreCase("Cookie")
                            && !name.equalsIgnoreCase("Proxy-Authorization"));
            redirected.uri(next);
            if (switchToGet) redirected.GET();
            request = redirected.build();
            https |= "https".equalsIgnoreCase(next.getScheme());
        }
    }

    private static boolean isPrivateOrReservedLiteralIp(String host) {
        String h = host.replace("[", "").replace("]", "");
        if (h.contains(":") && (h.startsWith("fc") || h.startsWith("fd"))) {
            return true;
        }
        if (h.startsWith("127.") || h.startsWith("10.") || h.startsWith("169.254.") || h.startsWith("0.") || h.startsWith("192.168.")) {
            return true;
        }
        if (h.startsWith("172.")) {
            String[] parts = h.split("\\.");
            if (parts.length == 4) {
                try {
                    int second = Integer.parseInt(parts[1]);
                    if (second >= 16 && second <= 31) return true;
                } catch (NumberFormatException ignored) {}
            }
        }
        if (h.startsWith("100.")) {
            String[] parts = h.split("\\.");
            if (parts.length == 4) {
                try {
                    int second = Integer.parseInt(parts[1]);
                    if (second >= 64 && second <= 127) return true;
                } catch (NumberFormatException ignored) {}
            }
        }
        return false;
    }
}
