package com.zeqi.application.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zeqi.worker.manager.BrowserLauncherResolver;
import com.zeqi.worker.manager.PlaywrightManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 应用启动引导器：
 * <ul>
 *     <li>{@code DESKTOP}（Tauri 壳）与 {@code SERVER}（NAS/Docker）模式：不弹出本地浏览器窗口；</li>
 *     <li>{@code DEV} 模式：仅打开 1 个干净的择栖主界面窗口（默认使用 Chrome/Edge {@code --app=} 独立无地址栏应用窗）；</li>
 *     <li>抓岗自动化浏览器默认按需懒启动，不再在应用启动时强行弹出第二个浏览器窗口或阻塞启动。</li>
 * </ul>
 */
@Slf4j
@Component
public class StartupRunner implements ApplicationRunner {

    private static final int FRONTEND_PORT = 6866;
    private static final String FRONTEND_URL = "http://localhost:" + FRONTEND_PORT;
    private static final ObjectMapper PREFS_MAPPER = new ObjectMapper();

    @Value("${server.port:9527}")
    private int backendPort;

    @Autowired
    private PlaywrightManager playwrightManager;

    @Autowired(required = false)
    private ZeQiRuntimeProperties runtimeProperties;

    private ZeQiRuntimeProperties getRuntimeProperties() {
        return runtimeProperties != null ? runtimeProperties : new ZeQiRuntimeProperties();
    }

    @Override
    public void run(ApplicationArguments args) {
        ZeQiRuntimeProperties props = getRuntimeProperties();
        ZeQiRuntimeProperties.RunMode mode = props.getResolvedRunMode();

        if (mode == ZeQiRuntimeProperties.RunMode.DESKTOP) {
            log.info("运行模式为 DESKTOP，由桌面壳托管主界面窗口（http://127.0.0.1:{}），跳过自动打开浏览器", backendPort);
        } else if (mode == ZeQiRuntimeProperties.RunMode.SERVER) {
            log.info("运行模式为 SERVER，无头服务模式跳过自动打开本地浏览器（端口 {}）", backendPort);
        } else if (!props.getBrowser().isAutoOpenUi()) {
            log.info("已关闭启动自动打开界面（zeqi.browser.auto-open-ui=false），请手动访问 http://127.0.0.1:{}", backendPort);
        } else {
            String urlToOpen = determineUrlToOpen();
            if (urlToOpen != null) {
                openUiWindow(urlToOpen, props);
            } else {
                log.info("未找到可用的管理页面，跳过自动打开窗口");
            }
        }

        // 抓岗浏览器默认按需懒启动：仅在显式开启 eagerInit 时预热 Boss，且失败不阻断应用启动
        if (props.getBrowser().isEagerInit()) {
            try {
                playwrightManager.ensurePlatformReady("boss");
            } catch (Exception e) {
                log.warn("抓岗浏览器预热失败（不影响工作台正常使用，后续可点击平台登录重试）: {}", e.getMessage());
            }
        } else {
            log.info("抓岗浏览器已设为按需懒启动模式：首次点击平台登录或采集时才会拉起受控浏览器。");
        }
    }

    /**
     * 确定要打开的 URL：优先前端 dev 服务（6866），其次后端静态资源（文件系统或 JAR classpath:/dist/）。
     */
    String determineUrlToOpen() {
        if (isServiceRunning(FRONTEND_PORT)) {
            return FRONTEND_URL;
        }
        if (hasStaticResources()) {
            log.info("检测到后端静态资源，使用主服务地址 http://127.0.0.1:{}", backendPort);
            return "http://127.0.0.1:" + backendPort;
        }
        log.info("未检测到前端开发服务或静态资源");
        return null;
    }

    private boolean isServiceRunning(int port) {
        String[] hosts = {"127.0.0.1", "[::1]", "localhost"};

        for (String host : hosts) {
            try {
                HttpURLConnection connection = (HttpURLConnection) URI.create("http://" + host + ":" + port)
                        .toURL()
                        .openConnection();

                connection.setConnectTimeout(1500);
                connection.setReadTimeout(1500);
                connection.setRequestMethod("GET");
                connection.setInstanceFollowRedirects(false);

                int responseCode = connection.getResponseCode();
                connection.disconnect();

                if (responseCode >= 200 && responseCode < 500) {
                    log.debug("检测到端口 {} 的服务 (地址: {})", port, host);
                    return true;
                }
            } catch (Exception e) {
                log.debug("端口 {} HTTP服务检测失败 ({}): {}", port, host, e.getMessage());
            }
        }
        return false;
    }

    /**
     * 检查是否存在可用静态资源（同时兼容源码目录 src/main/resources/dist 与 Fat Jar 内嵌 classpath:/dist/index.html）。
     */
    boolean hasStaticResources() {
        try {
            java.io.File distDir = new java.io.File("src/main/resources/dist");
            if (distDir.exists() && distDir.isDirectory()) {
                java.io.File[] files = distDir.listFiles(file -> !file.getName().startsWith("."));
                if (files != null && files.length > 0) {
                    log.info("发现文件系统静态资源目录: {}, 文件数: {}", distDir.getAbsolutePath(), files.length);
                    return true;
                }
            }
            if (new ClassPathResource("dist/index.html").exists()) {
                log.info("发现 JAR 内嵌静态资源: classpath:/dist/index.html");
                return true;
            }
            if (new ClassPathResource("static/index.html").exists()) {
                log.info("发现 JAR 内嵌静态资源: classpath:/static/index.html");
                return true;
            }
        } catch (Exception e) {
            log.debug("检查静态资源时出错: {}", e.getMessage());
        }
        return false;
    }

    private void openUiWindow(String url, ZeQiRuntimeProperties props) {
        String osName = System.getProperty("os.name", "");
        Optional<BrowserLauncherResolver.ResolvedBrowser> browser = props.getBrowser().isUiAppWindow()
                ? BrowserLauncherResolver.resolveBrowser(props)
                : Optional.empty();

        if (browser.isPresent()) {
            Path uiProfileDir = props.resolveUiBrowserProfileDir();
            try {
                Files.createDirectories(uiProfileDir);
                disablePasswordPromptInUiProfile(uiProfileDir);
            } catch (IOException e) {
                log.debug("创建独立窗口 profile 目录失败（继续尝试启动）: {}", e.getMessage());
            }
        }

        List<String> command = buildUiLaunchCommand(url, props, browser, osName);
        if (command.isEmpty()) {
            log.warn("当前操作系统不支持自动打开窗口，请手动访问: {}", url);
            return;
        }

        try {
            new ProcessBuilder(command).start();
            if (browser.isPresent() && props.getBrowser().isUiAppWindow()) {
                log.info("已以独立无地址栏应用窗口打开择栖工作台: {} (浏览器: {})", url, browser.get().describe());
            } else {
                log.info("已通过系统默认浏览器打开择栖工作台: {}", url);
            }
        } catch (IOException e) {
            log.error("打开主界面窗口失败: {}", e.getMessage());
            log.info("请手动访问管理页面: {}", url);
        }
    }

    static List<String> buildUiLaunchCommand(
            String url,
            ZeQiRuntimeProperties props,
            Optional<BrowserLauncherResolver.ResolvedBrowser> browser,
            String osName
    ) {
        if (props != null && props.getBrowser().isUiAppWindow() && browser != null && browser.isPresent()) {
            Path uiProfileDir = props.resolveUiBrowserProfileDir();
            return List.of(
                    browser.get().executablePath().toString(),
                    "--app=" + url,
                    "--user-data-dir=" + uiProfileDir.toAbsolutePath().normalize(),
                    "--window-size=1400,900",
                    "--no-first-run",
                    "--no-default-browser-check",
                    "--disable-session-crashed-bubble",
                    "--hide-crash-restore-bubble"
            );
        }

        String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return List.of("cmd", "/c", "start", "", url);
        }
        if (os.contains("mac")) {
            return List.of("open", url);
        }
        if (os.contains("nix") || os.contains("nux")) {
            return List.of("xdg-open", url);
        }
        return List.of();
    }

    /**
     * 为择栖专用 --app= 独立窗口 profile 关闭 Chrome/Edge 密码保存提示，
     * 避免本地工作台（如设置页 API Key 等输入）误触发浏览器「保存密码」弹窗；
     * 仅作用于隔离的 ui-profile 目录，绝不影响用户日常浏览器配置。
     */
    static void disablePasswordPromptInUiProfile(Path uiProfileDir) {
        if (uiProfileDir == null) {
            return;
        }
        try {
            Path defaultDir = uiProfileDir.resolve("Default");
            Files.createDirectories(defaultDir);
            Path prefsFile = defaultDir.resolve("Preferences");

            ObjectNode root;
            if (Files.isRegularFile(prefsFile) && Files.size(prefsFile) > 0) {
                JsonNode parsed = PREFS_MAPPER.readTree(Files.readString(prefsFile, StandardCharsets.UTF_8));
                if (!(parsed instanceof ObjectNode existing)) {
                    return;
                }
                root = existing;
            } else {
                root = PREFS_MAPPER.createObjectNode();
            }

            boolean changed = false;
            if (!root.has("credentials_enable_service") || root.get("credentials_enable_service").asBoolean(true)) {
                root.put("credentials_enable_service", false);
                changed = true;
            }
            if (!root.has("credentials_enable_autosignin") || root.get("credentials_enable_autosignin").asBoolean(true)) {
                root.put("credentials_enable_autosignin", false);
                changed = true;
            }

            ObjectNode profileNode;
            JsonNode existingProfile = root.get("profile");
            if (existingProfile instanceof ObjectNode obj) {
                profileNode = obj;
            } else {
                profileNode = PREFS_MAPPER.createObjectNode();
                root.set("profile", profileNode);
                changed = true;
            }
            if (!profileNode.has("password_manager_enabled") || profileNode.get("password_manager_enabled").asBoolean(true)) {
                profileNode.put("password_manager_enabled", false);
                changed = true;
            }
            if (!profileNode.has("password_manager_leak_detection") || profileNode.get("password_manager_leak_detection").asBoolean(true)) {
                profileNode.put("password_manager_leak_detection", false);
                changed = true;
            }

            if (changed) {
                Files.writeString(prefsFile, PREFS_MAPPER.writeValueAsString(root), StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            log.debug("写入独立窗口禁用密码提示偏好失败（可忽略）: {}", e.getMessage());
        }
    }
}
