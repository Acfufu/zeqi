package com.zeqi.worker.manager;

import com.zeqi.application.config.ZeQiRuntimeProperties;
import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 跨平台浏览器与 Patchright 运行时解析器。
 * <p>
 * 浏览器优先级链（抓岗自动化与独立 --app= 桌面窗共用）：
 * <ol>
 *     <li>显式指定：{@code zeqi.browser.executable} / {@code ZEQI_BROWSER_EXECUTABLE}</li>
 *     <li>内置便携 Chrome：{@code <runtime>/chrome/chrome.exe}（以及常见绿色解压布局）</li>
 *     <li>宿主机已安装的正式版 Google Chrome</li>
 *     <li>兜底系统浏览器：Windows/macOS Microsoft Edge 或 Linux Chromium</li>
 * </ol>
 */
@Slf4j
public final class BrowserLauncherResolver {

    public enum BrowserSource {
        EXPLICIT("自定义浏览器"),
        BUNDLED_CHROME("内置便携 Chrome"),
        SYSTEM_CHROME("本机 Google Chrome"),
        SYSTEM_EDGE("系统 Microsoft Edge"),
        SYSTEM_CHROMIUM("系统 Chromium");

        private final String label;

        BrowserSource(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    public record ResolvedBrowser(BrowserSource source, Path executablePath) {
        public String describe() {
            return source.getLabel() + " (" + executablePath + ")";
        }
    }

    private BrowserLauncherResolver() {
    }

    public static Optional<ResolvedBrowser> resolveBrowser(ZeQiRuntimeProperties props) {
        return resolveBrowser(
                props,
                System.getProperty("os.name", ""),
                System.getenv()
        );
    }

    static Optional<ResolvedBrowser> resolveBrowser(
            ZeQiRuntimeProperties props,
            String osName,
            Map<String, String> env
    ) {
        ZeQiRuntimeProperties effective = props != null ? props : new ZeQiRuntimeProperties();
        String osLower = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        boolean isWindows = osLower.contains("win");
        boolean isMac = osLower.contains("mac");

        // 1. 显式配置（最高优先级）
        String explicit = effective.getBrowser() != null ? effective.getBrowser().getExecutable() : null;
        if (explicit != null && !explicit.isBlank()) {
            Path explicitPath = Paths.get(explicit.trim()).toAbsolutePath().normalize();
            if (Files.isRegularFile(explicitPath)) {
                return Optional.of(new ResolvedBrowser(BrowserSource.EXPLICIT, explicitPath));
            }
            log.warn("显式配置的浏览器可执行文件不存在，将自动尝试下一优先级: {}", explicitPath);
        }

        // 2. 内置便携 Chrome（放进 runtime/chrome/ 即可 100% 强制使用）
        for (Path runtimeDir : effective.resolveRuntimeDirCandidates()) {
            for (Path candidate : bundledChromeCandidates(runtimeDir, isWindows, isMac)) {
                if (Files.isRegularFile(candidate)) {
                    return Optional.of(new ResolvedBrowser(BrowserSource.BUNDLED_CHROME, candidate.toAbsolutePath().normalize()));
                }
            }
        }

        // 3. 宿主机正式版 Google Chrome
        for (Path candidate : systemChromeCandidates(isWindows, isMac, env)) {
            if (Files.isRegularFile(candidate)) {
                return Optional.of(new ResolvedBrowser(BrowserSource.SYSTEM_CHROME, candidate.toAbsolutePath().normalize()));
            }
        }

        // 4. 系统 Edge / Linux Chromium 兜底
        for (Path candidate : systemFallbackBrowserCandidates(isWindows, isMac, env)) {
            if (Files.isRegularFile(candidate)) {
                BrowserSource source = (!isWindows && !isMac && candidate.getFileName().toString().toLowerCase(Locale.ROOT).contains("chromium"))
                        ? BrowserSource.SYSTEM_CHROMIUM
                        : BrowserSource.SYSTEM_EDGE;
                return Optional.of(new ResolvedBrowser(source, candidate.toAbsolutePath().normalize()));
            }
        }

        return Optional.empty();
    }

    /**
     * 解析 Patchright driver 目录（要求目录内存在 package/cli.js）。
     * 优先检查便携 runtime/patchright-driver，再兼容 Gradle 开发态 build/patchright-driver。
     */
    public static Optional<Path> resolvePatchrightDriver(ZeQiRuntimeProperties props) {
        ZeQiRuntimeProperties effective = props != null ? props : new ZeQiRuntimeProperties();
        Set<Path> candidates = new LinkedHashSet<>();

        for (Path runtimeDir : effective.resolveRuntimeDirCandidates()) {
            candidates.add(runtimeDir.resolve("patchright-driver"));
        }

        Path workDir = effective.resolveWorkDir();
        candidates.add(workDir.resolve("build").resolve("patchright-driver"));
        candidates.add(workDir.resolve("patchright-driver"));
        Path parent = workDir.getParent();
        if (parent != null) {
            candidates.add(parent.resolve("build").resolve("patchright-driver"));
        }

        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate.resolve("package").resolve("cli.js"))) {
                return Optional.of(candidate.toAbsolutePath().normalize());
            }
        }
        return Optional.empty();
    }

    /**
     * 解析 Node.js 可执行文件：优先使用便携 runtime/node/，再回退宿主 PATH。
     */
    public static Optional<Path> resolveNodeExecutable(ZeQiRuntimeProperties props) {
        return resolveNodeExecutable(props, System.getProperty("os.name", ""), System.getenv());
    }

    static Optional<Path> resolveNodeExecutable(
            ZeQiRuntimeProperties props,
            String osName,
            Map<String, String> env
    ) {
        ZeQiRuntimeProperties effective = props != null ? props : new ZeQiRuntimeProperties();
        boolean isWindows = osName != null && osName.toLowerCase(Locale.ROOT).contains("win");
        String exeName = isWindows ? "node.exe" : "node";

        // 1. 环境变量显式指定（Windows 环境变量键大小写不敏感）
        String explicitNode = getEnvIgnoreCase(env, "PLAYWRIGHT_NODEJS_PATH");
        if (explicitNode != null && !explicitNode.isBlank()) {
            Path p = Paths.get(explicitNode.trim()).toAbsolutePath().normalize();
            if (Files.isRegularFile(p)) {
                return Optional.of(p);
            }
        }

        // 2. 内置便携 runtime/node
        for (Path runtimeDir : effective.resolveRuntimeDirCandidates()) {
            List<Path> bundledCandidates = isWindows
                    ? List.of(
                            runtimeDir.resolve("node").resolve("node.exe"),
                            runtimeDir.resolve("node.exe"))
                    : List.of(
                            runtimeDir.resolve("node").resolve("bin").resolve("node"),
                            runtimeDir.resolve("node").resolve("node"));
            for (Path candidate : bundledCandidates) {
                if (Files.isRegularFile(candidate)) {
                    return Optional.of(candidate.toAbsolutePath().normalize());
                }
            }
        }

        // 3. 宿主机 PATH（Windows 上 System.getenv() 键名常为 "Path" 而非 "PATH"）
        String pathEnv = getEnvIgnoreCase(env, "PATH");
        if (pathEnv != null && !pathEnv.isBlank()) {
            for (String entry : pathEnv.split(File.pathSeparator)) {
                if (entry == null || entry.isBlank()) {
                    continue;
                }
                try {
                    Path candidate = Paths.get(entry.trim()).resolve(exeName);
                    if (Files.isRegularFile(candidate)) {
                        return Optional.of(candidate.toAbsolutePath().normalize());
                    }
                } catch (Exception ignored) {
                    // PATH 中可能包含非法字符，忽略该条目
                }
            }
        }
        return Optional.empty();
    }

    private static List<Path> bundledChromeCandidates(Path runtimeDir, boolean isWindows, boolean isMac) {
        if (isWindows) {
            return List.of(
                    runtimeDir.resolve("chrome").resolve("chrome.exe"),
                    runtimeDir.resolve("chrome").resolve("Application").resolve("chrome.exe"),
                    runtimeDir.resolve("chrome").resolve("App").resolve("Chrome-bin").resolve("chrome.exe")
            );
        }
        if (isMac) {
            return List.of(
                    runtimeDir.resolve("chrome").resolve("Google Chrome.app")
                            .resolve("Contents").resolve("MacOS").resolve("Google Chrome"),
                    runtimeDir.resolve("chrome").resolve("chrome")
            );
        }
        return List.of(
                runtimeDir.resolve("chrome").resolve("chrome"),
                runtimeDir.resolve("chrome").resolve("google-chrome")
        );
    }

    private static List<Path> systemChromeCandidates(boolean isWindows, boolean isMac, Map<String, String> env) {
        Set<Path> list = new LinkedHashSet<>();
        if (isWindows) {
            addIfBasePresent(list, env, "ProgramFiles", "Google", "Chrome", "Application", "chrome.exe");
            addIfBasePresent(list, env, "ProgramFiles(x86)", "Google", "Chrome", "Application", "chrome.exe");
            addIfBasePresent(list, env, "LOCALAPPDATA", "Google", "Chrome", "Application", "chrome.exe");
            // 若调用方传入精简环境变量未含 ProgramFiles，仍保留标准默认安装盘符兜底
            if (env == null || env.isEmpty()) {
                list.add(Paths.get("C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe"));
                list.add(Paths.get("C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe"));
            }
        } else if (isMac) {
            list.add(Paths.get("/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"));
        } else {
            list.add(Paths.get("/usr/bin/google-chrome"));
            list.add(Paths.get("/usr/bin/google-chrome-stable"));
            list.add(Paths.get("/opt/google/chrome/chrome"));
        }
        return new ArrayList<>(list);
    }

    private static List<Path> systemFallbackBrowserCandidates(boolean isWindows, boolean isMac, Map<String, String> env) {
        Set<Path> list = new LinkedHashSet<>();
        if (isWindows) {
            addIfBasePresent(list, env, "ProgramFiles(x86)", "Microsoft", "Edge", "Application", "msedge.exe");
            addIfBasePresent(list, env, "ProgramFiles", "Microsoft", "Edge", "Application", "msedge.exe");
            addIfBasePresent(list, env, "LOCALAPPDATA", "Microsoft", "Edge", "Application", "msedge.exe");
            if (env == null || env.isEmpty()) {
                list.add(Paths.get("C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe"));
                list.add(Paths.get("C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe"));
            }
        } else if (isMac) {
            list.add(Paths.get("/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge"));
        } else {
            list.add(Paths.get("/usr/bin/microsoft-edge"));
            list.add(Paths.get("/usr/bin/microsoft-edge-stable"));
            list.add(Paths.get("/usr/bin/chromium"));
            list.add(Paths.get("/usr/bin/chromium-browser"));
        }
        return new ArrayList<>(list);
    }

    private static void addIfBasePresent(Set<Path> target, Map<String, String> env, String envKey, String... subPaths) {
        String base = getEnvIgnoreCase(env, envKey);
        if (base == null || base.isBlank()) {
            return;
        }
        Path p = Paths.get(base.trim());
        for (String sub : subPaths) {
            p = p.resolve(sub);
        }
        target.add(p.normalize());
    }

    /**
     * Windows 上 {@link System#getenv()} 返回的 Map 按精确大小写匹配键（如 "ProgramFiles"、"Path"），
     * 这里统一按大小写不敏感查找，避免因 "PROGRAMFILES" vs "ProgramFiles" 漏查。
     */
    static String getEnvIgnoreCase(Map<String, String> env, String targetKey) {
        if (env == null || targetKey == null) {
            return null;
        }
        String direct = env.get(targetKey);
        if (direct != null) {
            return direct;
        }
        for (Map.Entry<String, String> entry : env.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(targetKey)) {
                return entry.getValue();
            }
        }
        return null;
    }
}
