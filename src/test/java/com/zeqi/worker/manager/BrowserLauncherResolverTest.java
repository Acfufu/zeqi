package com.zeqi.worker.manager;

import com.zeqi.application.config.ZeQiRuntimeProperties;
import com.zeqi.application.entity.CookieEntity;
import com.zeqi.application.service.CookieService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BrowserLauncherResolverTest {

    @TempDir
    Path tempDir;

    @Test
    void browserPriorityPrefersExplicitOverBundledOverSystemChromeOverEdge() throws Exception {
        Path runtimeDir = tempDir.resolve("runtime");
        Path explicitExe = createFakeFile(tempDir.resolve("custom").resolve("my-chrome.exe"));
        Path bundledExe = createFakeFile(runtimeDir.resolve("chrome").resolve("chrome.exe"));
        Path programFiles = tempDir.resolve("ProgramFiles");
        Path programFilesX86 = tempDir.resolve("ProgramFilesX86");
        Path systemChrome = createFakeFile(programFiles.resolve("Google/Chrome/Application/chrome.exe"));
        Path systemEdge = createFakeFile(programFilesX86.resolve("Microsoft/Edge/Application/msedge.exe"));

        Map<String, String> env = Map.of(
                // 刻意使用 Windows System.getenv() 真实混合大小写键名，验证大小写不敏感匹配
                "ProgramFiles", programFiles.toString(),
                "ProgramFiles(x86)", programFilesX86.toString()
        );

        // 1. 显式配置优先级最高
        ZeQiRuntimeProperties props = new ZeQiRuntimeProperties();
        props.setRuntimeDir(runtimeDir.toString());
        props.getBrowser().setExecutable(explicitExe.toString());

        Optional<BrowserLauncherResolver.ResolvedBrowser> r1 = BrowserLauncherResolver.resolveBrowser(props, "Windows 11", env);
        assertTrue(r1.isPresent());
        assertEquals(BrowserLauncherResolver.BrowserSource.EXPLICIT, r1.get().source());
        assertEquals(explicitExe.normalize(), r1.get().executablePath());

        // 2. 显式路径不存在时自动回退到内置便携 Chrome
        props.getBrowser().setExecutable(tempDir.resolve("missing.exe").toString());
        Optional<BrowserLauncherResolver.ResolvedBrowser> r2 = BrowserLauncherResolver.resolveBrowser(props, "Windows 11", env);
        assertTrue(r2.isPresent());
        assertEquals(BrowserLauncherResolver.BrowserSource.BUNDLED_CHROME, r2.get().source());
        assertEquals(bundledExe.normalize(), r2.get().executablePath());

        // 3. 删除内置便携 Chrome 后回退到宿主机 Chrome
        Files.delete(bundledExe);
        props.getBrowser().setExecutable("");
        Optional<BrowserLauncherResolver.ResolvedBrowser> r3 = BrowserLauncherResolver.resolveBrowser(props, "Windows 11", env);
        assertTrue(r3.isPresent());
        assertEquals(BrowserLauncherResolver.BrowserSource.SYSTEM_CHROME, r3.get().source());
        assertEquals(systemChrome.normalize(), r3.get().executablePath());

        // 4. 删除宿主机 Chrome 后兜底系统 Edge
        Files.delete(systemChrome);
        Optional<BrowserLauncherResolver.ResolvedBrowser> r4 = BrowserLauncherResolver.resolveBrowser(props, "Windows 11", env);
        assertTrue(r4.isPresent());
        assertEquals(BrowserLauncherResolver.BrowserSource.SYSTEM_EDGE, r4.get().source());
        assertEquals(systemEdge.normalize(), r4.get().executablePath());

        // 5. 全部缺失时返回 empty，不抛异常
        Files.delete(systemEdge);
        Optional<BrowserLauncherResolver.ResolvedBrowser> r5 = BrowserLauncherResolver.resolveBrowser(props, "Windows 11", env);
        assertTrue(r5.isEmpty());
    }

    @Test
    void supportsPortableAppsChromeBinLayoutAndLinuxBundledChrome() throws Exception {
        Path runtimeWin = tempDir.resolve("runtime-win");
        Path portableAppsChrome = createFakeFile(runtimeWin.resolve("chrome/App/Chrome-bin/chrome.exe"));
        ZeQiRuntimeProperties winProps = new ZeQiRuntimeProperties();
        winProps.setRuntimeDir(runtimeWin.toString());

        Optional<BrowserLauncherResolver.ResolvedBrowser> winResolved =
                BrowserLauncherResolver.resolveBrowser(winProps, "Windows 10", Map.of());
        assertTrue(winResolved.isPresent());
        assertEquals(BrowserLauncherResolver.BrowserSource.BUNDLED_CHROME, winResolved.get().source());
        assertEquals(portableAppsChrome.normalize(), winResolved.get().executablePath());

        Path runtimeLinux = tempDir.resolve("runtime-linux");
        Path linuxChrome = createFakeFile(runtimeLinux.resolve("chrome/chrome"));
        ZeQiRuntimeProperties linuxProps = new ZeQiRuntimeProperties();
        linuxProps.setRuntimeDir(runtimeLinux.toString());

        Optional<BrowserLauncherResolver.ResolvedBrowser> linuxResolved =
                BrowserLauncherResolver.resolveBrowser(linuxProps, "Linux", Map.of());
        assertTrue(linuxResolved.isPresent());
        assertEquals(BrowserLauncherResolver.BrowserSource.BUNDLED_CHROME, linuxResolved.get().source());
        assertEquals(linuxChrome.normalize(), linuxResolved.get().executablePath());
    }

    @Test
    void resolvesBundledPatchrightDriverAndNodeBeforeHostPath() throws Exception {
        Path runtimeDir = tempDir.resolve("runtime");
        Path driverCli = createFakeFile(runtimeDir.resolve("patchright-driver/package/cli.js"));
        Path bundledNode = createFakeFile(runtimeDir.resolve("node/node.exe"));
        Path pathDir = tempDir.resolve("host-bin");
        Path hostNode = createFakeFile(pathDir.resolve("node.exe"));

        ZeQiRuntimeProperties props = new ZeQiRuntimeProperties();
        props.setRuntimeDir(runtimeDir.toString());

        Optional<Path> driver = BrowserLauncherResolver.resolvePatchrightDriver(props);
        assertTrue(driver.isPresent());
        assertEquals(driverCli.getParent().getParent().normalize(), driver.get());

        // 优先使用 runtime/node/node.exe，不受宿主 PATH 干扰（刻意使用 Windows 常见 "Path" 混合大小写键名）
        Optional<Path> node = BrowserLauncherResolver.resolveNodeExecutable(
                props, "Windows 11", Map.of("Path", pathDir.toString())
        );
        assertTrue(node.isPresent());
        assertEquals(bundledNode.normalize(), node.get());

        // 若无内置 node，则回退宿主 PATH
        Files.delete(bundledNode);
        Optional<Path> fallbackNode = BrowserLauncherResolver.resolveNodeExecutable(
                props, "Windows 11", Map.of("Path", pathDir.toString())
        );
        assertTrue(fallbackNode.isPresent());
        assertEquals(hostNode.normalize(), fallbackNode.get());
    }

    @Test
    void playwrightManagerLazyStandbyStateIsCleanAndSafeWithoutBrowser() throws Exception {
        ZeQiRuntimeProperties isolated = new ZeQiRuntimeProperties();
        isolated.setDataDir(tempDir.resolve("fresh-user").toString());
        PlaywrightManager pm = new PlaywrightManager();
        var runtimeField = PlaywrightManager.class.getDeclaredField("runtimeProperties");
        runtimeField.setAccessible(true);
        runtimeField.set(pm, isolated);
        var cookies = mock(CookieService.class);
        var cookieField = PlaywrightManager.class.getDeclaredField("cookieService");
        cookieField.setAccessible(true);
        cookieField.set(pm, cookies);

        try {
            assertFalse(pm.isInitialized());
            assertFalse(pm.isPlatformReady("boss"));
            assertFalse(pm.isLoggedIn("boss"));
            assertFalse(pm.hasSavedSession("boss"), "全新用户无 Cookie 且无 browser-data 时应为未存凭证");
            assertTrue(pm.isLoginChecked("boss"), "懒启动待命状态下不应让前端永久卡在“检测中”转圈");
            assertTrue(pm.getActivePlatforms().isEmpty());

            // 其他平台打开后也会创建共享的 Cookies 文件，只有 BOSS 自己的有效凭证才可唤醒。
            createFakeFile(isolated.resolveBrowserDataDir().resolve("Default/Network/Cookies"));
            assertFalse(pm.hasSavedSession("boss"));
            CookieEntity bossSession = new CookieEntity();
            bossSession.setCookieValue("""
                    [{"name":"bst","value":"test-session","domain":".zhipin.com","path":"/"}]
                    """);
            when(cookies.getCookieByPlatform("boss")).thenReturn(bossSession);
            assertTrue(pm.hasSavedSession("boss"));

            when(cookies.clearCookieByPlatform("boss", "manual logout")).thenReturn(true);
            assertDoesNotThrow(() -> pm.logout("boss"));
            assertFalse(pm.hasSavedSession("boss"), "主动退出登录后不再视为已存凭证");
            assertDoesNotThrow(() -> pm.saveCookiesToDb("boss", "noop"));
        } finally {
            assertDoesNotThrow(pm::destroy);
        }
    }

    @Test
    void hasValidPersistedCookiesRejectsAnonymousTrackingCookiesAndAcceptsAuthTokens() {
        PlaywrightManager pm = new PlaywrightManager();
        long future = (System.currentTimeMillis() / 1000L) + 86_400L;
        long past = (System.currentTimeMillis() / 1000L) - 86_400L;

        // 智联：仅含匿名访客/统计 Cookie 时绝不误判为已存凭证；必须含未过期的 at 或 rt
        String zhilianTrackingOnly = """
                [
                  {"name":"x-zp-client-id","value":"anon-1","domain":".zhaopin.com","path":"/","expires":%d},
                  {"name":"sensorsdata2015jssdkcross","value":"track","domain":".zhaopin.com","path":"/","expires":%d},
                  {"name":"Hm_lvt_7fa4effa","value":"123","domain":".zhaopin.com","path":"/","expires":%d}
                ]
                """.formatted(future, future, future);
        assertFalse(pm.hasValidPersistedCookies("zhilian", zhilianTrackingOnly));
        String zhilianExpiredAt = """
                [{"name":"at","value":"tok","domain":".zhaopin.com","path":"/","expires":%d}]
                """.formatted(past);
        assertFalse(pm.hasValidPersistedCookies("zhilian", zhilianExpiredAt));
        String zhilianValidAt = """
                [{"name":"at","value":"tok","domain":".zhaopin.com","path":"/","expires":%d}]
                """.formatted(future);
        assertTrue(pm.hasValidPersistedCookies("zhilian", zhilianValidAt));

        // 猎聘：仅含 __uuid / 统计 Cookie 不算登录；含 lt_auth 才算已存凭证
        String liepinTrackingOnly = """
                [{"name":"__uuid","value":"u1","domain":".liepin.com","path":"/","expires":%d}]
                """.formatted(future);
        assertFalse(pm.hasValidPersistedCookies("liepin", liepinTrackingOnly));
        String liepinValidAuth = """
                [{"name":"lt_auth","value":"enc-token","domain":".liepin.com","path":"/","expires":%d}]
                """.formatted(future);
        assertTrue(pm.hasValidPersistedCookies("liepin", liepinValidAuth));

        // 51job：仅含 guid 或匿名语言设置 51job=cenglish%3D0 不算登录；含 cusername/userid/ps 才算已存凭证
        String job51TrackingOnly = """
                [
                  {"name":"guid","value":"g1","domain":".51job.com","path":"/","expires":%d},
                  {"name":"51job","value":"cenglish%%3D0","domain":".51job.com","path":"/","expires":%d}
                ]
                """.formatted(future, future);
        assertFalse(pm.hasValidPersistedCookies("51job", job51TrackingOnly));
        String job51ValidAuth = """
                [{"name":"51job","value":"cusername%%3Dalice%%26userid%%3D1001","domain":".51job.com","path":"/","expires":%d}]
                """.formatted(future);
        assertTrue(pm.hasValidPersistedCookies("51job", job51ValidAuth));
    }

    private static Path createFakeFile(Path path) throws Exception {
        Files.createDirectories(path.getParent());
        return Files.writeString(path, "stub");
    }
}
