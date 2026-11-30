package com.zeqi.application.update;

import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Locale;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/** HTTPS 更新源、断点续传和流式正文的取消及空闲超时。 */
@Slf4j
public class UpdateMirrorDownloader {
    public static final int MAX_MANIFEST_BYTES = 512 * 1024;
    public static final int MAX_SIGNATURE_BYTES = 4096;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(12);
    private static final Duration MANIFEST_TIMEOUT = Duration.ofSeconds(20);
    private static final Duration HEADER_TIMEOUT = Duration.ofSeconds(30);
    private static final String USER_AGENT = "ZeQi-Updater/1.0";
    private static final ScheduledThreadPoolExecutor WATCHDOG = new ScheduledThreadPoolExecutor(1, runnable -> {
        Thread thread = new Thread(runnable, "zeqi-updater-body-timeout");
        thread.setDaemon(true);
        return thread;
    });

    static {
        WATCHDOG.setRemoveOnCancelPolicy(true);
    }

    private final boolean allowLoopbackHttp;
    private final Duration bodyIdleTimeout;

    public UpdateMirrorDownloader() {
        this(false);
    }

    UpdateMirrorDownloader(boolean allowLoopbackHttp) {
        this(allowLoopbackHttp, Duration.ofSeconds(30));
    }

    UpdateMirrorDownloader(boolean allowLoopbackHttp, Duration bodyIdleTimeout) {
        this.allowLoopbackHttp = allowLoopbackHttp;
        this.bodyIdleTimeout = bodyIdleTimeout;
    }

    byte[] fetchBytes(String rawUrl, int maxBytes, String proxyUrl) throws IOException {
        URI uri = validateDownloadUri(rawUrl);
        HttpRequest request = request(uri, MANIFEST_TIMEOUT).header("Cache-Control", "no-cache").build();
        Transfer transfer = new Transfer();
        return receive(request, proxyUrl, transfer, (code, headers, in) -> {
            if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
            var out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = read(in, buffer, transfer)) != -1) {
                if (out.size() + n > maxBytes) throw new IOException("更新清单响应超过安全上限");
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        });
    }

    void downloadFileWithFallback(
            List<String> urls,
            Path targetFile,
            long expectedSize,
            String expectedSha256,
            String proxyUrl,
            Transfer transfer,
            BiConsumer<Long, Long> progress
    ) throws IOException {
        if (!UpdateTrustAnchor.isValidSha256Hex(expectedSha256) || expectedSize <= 0) {
            throw new IOException("清单缺少有效的组件大小或 SHA-256");
        }
        targetFile = UpdatePaths.checked(targetFile);
        Files.createDirectories(targetFile.getParent());
        Path partFile = UpdatePaths.checked(targetFile.resolveSibling(targetFile.getFileName() + ".part"));

        if (Files.isRegularFile(targetFile) && matchesFile(targetFile, expectedSize, expectedSha256)) {
            if (progress != null) progress.accept(expectedSize, expectedSize);
            return;
        }

        IOException lastError = null;
        for (String rawUrl : urls) {
            transfer.checkCancelled();
            try {
                URI uri = validateDownloadUri(rawUrl);
                boolean resumed = downloadSingleUrl(uri, partFile, expectedSize, proxyUrl, transfer, progress);
                if (!matchesFile(partFile, expectedSize, expectedSha256) && resumed) {
                    Files.deleteIfExists(UpdatePaths.checked(partFile));
                    downloadSingleUrl(uri, partFile, expectedSize, proxyUrl, transfer, progress);
                }
                if (!matchesFile(partFile, expectedSize, expectedSha256)) {
                    Files.deleteIfExists(UpdatePaths.checked(partFile));
                    throw new IOException("组件大小或 SHA-256 校验不匹配");
                }
                transfer.checkCancelled();
                Files.move(UpdatePaths.checked(partFile), UpdatePaths.checked(targetFile),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (CancelledException e) {
                throw e;
            } catch (IOException e) {
                transfer.checkCancelled();
                lastError = e;
                log.warn("更新镜像下载失败，准备切换下一个源: {}", e.getMessage());
            }
        }
        throw new IOException("各更新源均未能下载并校验组件", lastError);
    }

    private static boolean matchesFile(Path file, long expectedSize, String sha256) throws IOException {
        return Files.size(UpdatePaths.checked(file)) == expectedSize
                && UpdateTrustAnchor.sha256Matches(UpdateTrustAnchor.sha256Hex(file), sha256);
    }

    /** 返回是否保留了旧分片，用于校验失败时从该来源重下。 */
    private boolean downloadSingleUrl(
            URI uri, Path partFile, long expectedSize, String proxyUrl,
            Transfer transfer, BiConsumer<Long, Long> progress
    ) throws IOException {
        UpdatePaths.checked(partFile);
        long existing = Files.isRegularFile(partFile) ? Files.size(partFile) : 0;
        if (existing > expectedSize) {
            Files.delete(UpdatePaths.checked(partFile));
            existing = 0;
        }
        long start = existing;
        HttpRequest.Builder request = request(uri, HEADER_TIMEOUT);
        if (start > 0) request.header("Range", "bytes=" + start + "-");

        return receive(request.build(), proxyUrl, transfer, (code, headers, in) -> {
            if (code == 416 && start == expectedSize) return true;
            boolean append = code == 206 && start > 0;
            if (append) {
                String contentRange = headers.firstValue("Content-Range").orElse("");
                String expectedRange = "bytes " + start + "-" + (expectedSize - 1) + "/" + expectedSize;
                if (!expectedRange.equals(contentRange)) {
                    throw new IOException("服务端返回异常 Content-Range");
                }
            } else if (code != 200) {
                if (code == 416) Files.deleteIfExists(UpdatePaths.checked(partFile));
                throw new IOException("HTTP " + code);
            }

            long downloaded = append ? start : 0;
            OpenOption[] options = {StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    append ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING,
                    LinkOption.NOFOLLOW_LINKS};
            try (var out = Files.newOutputStream(UpdatePaths.checked(partFile), options)) {
                byte[] buffer = new byte[32768];
                int n;
                while ((n = read(in, buffer, transfer)) != -1) {
                    downloaded += n;
                    if (downloaded > expectedSize) throw new IOException("文件大小超过清单声明上限");
                    out.write(buffer, 0, n);
                    if (progress != null) progress.accept(downloaded, expectedSize);
                }
            }
            if (downloaded != expectedSize) throw new IOException("更新文件传输未完成");
            return append;
        });
    }

    private <T> T receive(HttpRequest request, String proxyUrl, Transfer transfer, BodyReader<T> body) throws IOException {
        transfer.checkCancelled();
        try (HttpClient client = buildClient(request.uri(), proxyUrl)) {
            var future = client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());
            Runnable abortRequest = () -> {
                // 头部已到达时，取消 Future 不再关闭正文。
                future.whenComplete((response, error) -> {
                    if (response != null) closeQuietly(response.body());
                });
                future.cancel(true);
            };
            HttpResponse<InputStream> response;
            try {
                transfer.bind(abortRequest);
                response = future.get();
            } catch (InterruptedException e) {
                abortRequest.run();
                Thread.currentThread().interrupt();
                throw new IOException("下载被中断", e);
            } catch (ExecutionException | CancellationException e) {
                transfer.checkCancelled();
                throw new IOException("请求更新源失败: " + request.uri().getHost(), e);
            } finally {
                transfer.unbind(abortRequest);
            }
            try (InputStream in = response.body()) {
                Runnable abortBody = () -> closeQuietly(in);
                try {
                    transfer.bind(abortBody);
                    return body.read(response.statusCode(), response.headers(), in);
                } finally {
                    transfer.unbind(abortBody);
                }
            }
        }
    }

    private int read(InputStream in, byte[] buffer, Transfer transfer) throws IOException {
        transfer.checkCancelled();
        var settled = new AtomicBoolean();
        var deadline = WATCHDOG.schedule(() -> {
            if (settled.compareAndSet(false, true)) closeQuietly(in);
        }, bodyIdleTimeout.toMillis(), TimeUnit.MILLISECONDS);
        try {
            int count;
            try {
                count = in.read(buffer);
            } catch (IOException e) {
                transfer.checkCancelled();
                if (!settled.compareAndSet(false, true)) throw new IOException("更新源响应正文停传超时", e);
                throw e;
            }
            transfer.checkCancelled();
            if (!settled.compareAndSet(false, true)) throw new IOException("更新源响应正文停传超时");
            return count;
        } finally {
            settled.set(true);
            deadline.cancel(false);
        }
    }

    private static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (IOException ignored) {
        }
    }

    @FunctionalInterface
    private interface BodyReader<T> {
        T read(int code, HttpHeaders headers, InputStream in) throws IOException;
    }

    URI validateDownloadUri(String rawUrl) throws IOException {
        try {
            URI uri = URI.create(rawUrl.trim());
            if (uri.getHost() != null && uri.getUserInfo() == null
                    && ("https".equalsIgnoreCase(uri.getScheme())
                    || (allowLoopbackHttp && "http".equalsIgnoreCase(uri.getScheme()) && isLoopbackHost(uri.getHost())))) {
                return uri;
            }
        } catch (IllegalArgumentException ignored) {
        }
        throw new IOException("更新源地址无效，必须使用 HTTPS");
    }

    private static HttpRequest.Builder request(URI uri, Duration timeout) {
        return HttpRequest.newBuilder(uri).timeout(timeout).header("User-Agent", USER_AGENT).GET();
    }

    private HttpClient buildClient(URI targetUri, String proxyUrl) {
        var builder = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).followRedirects(HttpClient.Redirect.NORMAL);
        if (proxyUrl != null && !proxyUrl.isBlank() && !isLoopbackHost(targetUri.getHost())) {
            try {
                String raw = proxyUrl.trim();
                URI proxy = URI.create(raw.contains("://") ? raw : "http://" + raw);
                if (proxy.getHost() != null && proxy.getPort() > 0) {
                    builder.proxy(ProxySelector.of(new InetSocketAddress(proxy.getHost(), proxy.getPort())));
                }
            } catch (IllegalArgumentException e) {
                log.debug("忽略格式无效的更新代理配置");
            }
        }
        return builder.build();
    }

    private static boolean isLoopbackHost(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        return "localhost".equals(h) || "127.0.0.1".equals(h) || "::1".equals(h) || "[::1]".equals(h);
    }

    static final class Transfer {
        private volatile boolean cancelled;
        private Runnable abort;

        void cancel() {
            Runnable action;
            synchronized (this) {
                cancelled = true;
                action = abort;
            }
            if (action != null) action.run();
        }

        synchronized void bind(Runnable action) throws CancelledException {
            if (cancelled) {
                action.run();
                checkCancelled();
            }
            abort = action;
        }

        synchronized void unbind(Runnable action) {
            if (abort == action) abort = null;
        }

        boolean isCancelled() {
            return cancelled;
        }

        void checkCancelled() throws CancelledException {
            if (cancelled) throw new CancelledException("用户已取消更新下载");
        }
    }

    public static class CancelledException extends IOException {
        public CancelledException(String message) {
            super(message);
        }
    }
}
