package com.zeqi.application.config;

import com.zeqi.worker.manager.BrowserLauncherResolver;
import com.zeqi.worker.manager.PlaywrightManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.DefaultApplicationArguments;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ZeQiRuntimeFoundationTest {

    @TempDir
    Path tempDir;

    @Test
    void runtimePropertiesPreserveLegacyDevPathsWhenDataDirBlank() {
        ZeQiRuntimeProperties props = new ZeQiRuntimeProperties();
        Path workDir = props.resolveWorkDir();

        assertEquals(ZeQiRuntimeProperties.RunMode.DEV, props.getResolvedRunMode());
        assertFalse(props.hasExplicitDataDir());
        assertEquals(workDir.resolve("db").resolve("zeqi.db"), props.resolveDbFile());
        assertEquals(workDir.resolve("browser-data"), props.resolveBrowserDataDir());
        assertEquals(workDir.resolve("browser-ui-data"), props.resolveUiBrowserProfileDir());
        assertEquals(workDir.resolve("data").resolve("boss").resolve("resume"), props.resolveBossResumeDir());
        assertEquals(workDir.resolve("target").resolve("logs").resolve("zeqi.log"), props.resolveLogFile());
    }

    @Test
    void runtimePropertiesUnifyAllUserDataUnderExplicitDataDir() {
        ZeQiRuntimeProperties props = new ZeQiRuntimeProperties();
        props.setRunMode("desktop");
        props.setDataDir(tempDir.toString());

        assertEquals(ZeQiRuntimeProperties.RunMode.DESKTOP, props.getResolvedRunMode());
        assertTrue(props.hasExplicitDataDir());
        assertEquals(tempDir.resolve("db").resolve("zeqi.db").normalize(), props.resolveDbFile());
        assertEquals(tempDir.resolve("browser-data").normalize(), props.resolveBrowserDataDir());
        assertEquals(tempDir.resolve("ui-profile").normalize(), props.resolveUiBrowserProfileDir());
        assertEquals(tempDir.resolve("boss").resolve("resume").normalize(), props.resolveBossResumeDir());
        assertEquals(tempDir.resolve("logs").resolve("zeqi.log").normalize(), props.resolveLogFile());
        assertNotEquals(props.resolveBrowserDataDir(), props.resolveUiBrowserProfileDir(),
                "主界面应用窗 profile 必须与抓岗 browser-data 严格隔离");
    }

    @Test
    void runModeParsesDesktopServerAndAliases() {
        assertEquals(ZeQiRuntimeProperties.RunMode.DEV, ZeQiRuntimeProperties.RunMode.parse(null));
        assertEquals(ZeQiRuntimeProperties.RunMode.DEV, ZeQiRuntimeProperties.RunMode.parse("dev"));
        assertEquals(ZeQiRuntimeProperties.RunMode.DESKTOP, ZeQiRuntimeProperties.RunMode.parse("DESKTOP"));
        assertEquals(ZeQiRuntimeProperties.RunMode.DESKTOP, ZeQiRuntimeProperties.RunMode.parse("tauri"));
        assertEquals(ZeQiRuntimeProperties.RunMode.SERVER, ZeQiRuntimeProperties.RunMode.parse("server"));
        assertEquals(ZeQiRuntimeProperties.RunMode.SERVER, ZeQiRuntimeProperties.RunMode.parse("nas"));
        assertEquals(ZeQiRuntimeProperties.RunMode.SERVER, ZeQiRuntimeProperties.RunMode.parse("docker"));
    }

    @Test
    void bootstrapAppliesDbAndLogDefaultsAndCreatesDirectories() {
        Path dataRoot = tempDir.resolve("zeqi-nas-data");
        Properties sysProps = new Properties();

        ZeQiRuntimeBootstrap.applyDefaults(new String[0], Map.of("ZEQI_DATA_DIR", dataRoot.toString()), sysProps);

        assertTrue(Files.isDirectory(dataRoot.resolve("db")));
        assertTrue(Files.isDirectory(dataRoot.resolve("logs")));

        String dbUrl = sysProps.getProperty("ZEQI_DB_URL");
        assertNotNull(dbUrl);
        assertTrue(dbUrl.startsWith("jdbc:sqlite:"));
        assertTrue(dbUrl.endsWith("/db/zeqi.db?busy_timeout=5000&journal_mode=WAL"));
        assertFalse(dbUrl.contains("\\"), "SQLite JDBC URL 应统一使用正斜杠");

        String logFile = sysProps.getProperty("ZEQI_LOG_FILE");
        assertNotNull(logFile);
        assertTrue(logFile.endsWith("/logs/zeqi.log"));
    }

    @Test
    void bootstrapDoesNotOverwriteExplicitDbOrLogOverrides() {
        Path dataRoot = tempDir.resolve("zeqi-custom");
        Properties sysProps = new Properties();
        sysProps.setProperty("ZEQI_DB_URL", "jdbc:sqlite:/custom/my.db");

        ZeQiRuntimeBootstrap.applyDefaults(
                new String[]{"--logging.file.name=/custom/app.log"},
                Map.of("ZEQI_DATA_DIR", dataRoot.toString()),
                sysProps
        );

        assertEquals("jdbc:sqlite:/custom/my.db", sysProps.getProperty("ZEQI_DB_URL"));
        assertNull(sysProps.getProperty("ZEQI_LOG_FILE"));
    }

    @Test
    void bootstrapCopiesCleanTemplateDatabaseWhenTargetMissingAndPreservesExisting() throws Exception {
        Path templateDb = tempDir.resolve("template").resolve("zeqi.db");
        Files.createDirectories(templateDb.getParent());
        Files.writeString(templateDb, "CLEAN-TEMPLATE-BYTES");

        Path dataRoot = tempDir.resolve("fresh-portable-data");
        Properties sysProps = new Properties();
        ZeQiRuntimeBootstrap.applyDefaults(
                new String[0],
                Map.of(
                        "ZEQI_DATA_DIR", dataRoot.toString(),
                        "ZEQI_DB_TEMPLATE", templateDb.toString()
                ),
                sysProps
        );

        Path targetDb = dataRoot.resolve("db").resolve("zeqi.db");
        assertTrue(Files.isRegularFile(targetDb));
        assertEquals("CLEAN-TEMPLATE-BYTES", Files.readString(targetDb));

        // 已有用户数据时绝不覆盖
        Files.writeString(targetDb, "USER-EXISTING-DATA");
        ZeQiRuntimeBootstrap.applyDefaults(
                new String[0],
                Map.of(
                        "ZEQI_DATA_DIR", dataRoot.toString(),
                        "ZEQI_DB_TEMPLATE", templateDb.toString()
                ),
                new Properties()
        );
        assertEquals("USER-EXISTING-DATA", Files.readString(targetDb));
    }

    @Test
    void startupRunnerBuildsCleanChromeAppWindowCommandWithIsolatedProfile() {
        ZeQiRuntimeProperties props = new ZeQiRuntimeProperties();
        props.setDataDir(tempDir.toString());
        props.getBrowser().setUiAppWindow(true);

        Path fakeChrome = tempDir.resolve("runtime").resolve("chrome").resolve("chrome.exe");
        BrowserLauncherResolver.ResolvedBrowser browser = new BrowserLauncherResolver.ResolvedBrowser(
                BrowserLauncherResolver.BrowserSource.BUNDLED_CHROME, fakeChrome
        );

        List<String> cmd = StartupRunner.buildUiLaunchCommand(
                "http://127.0.0.1:9527", props, Optional.of(browser), "Windows 11"
        );

        assertEquals(fakeChrome.toString(), cmd.get(0));
        assertTrue(cmd.contains("--app=http://127.0.0.1:9527"));
        assertTrue(cmd.contains("--user-data-dir=" + tempDir.resolve("ui-profile").toAbsolutePath().normalize()));
        assertTrue(cmd.contains("--no-first-run"));
        assertTrue(cmd.contains("--disable-session-crashed-bubble"));
    }

    @Test
    void startupRunnerDisablesPasswordManagerInIsolatedUiProfileWithoutClobberingPrefs() throws Exception {
        Path uiProfile = tempDir.resolve("ui-profile-prefs");
        Path defaultDir = uiProfile.resolve("Default");
        Files.createDirectories(defaultDir);
        Path prefsFile = defaultDir.resolve("Preferences");
        Files.writeString(prefsFile, "{\"browser\":{\"custom_flag\":true},\"profile\":{\"name\":\"ZeQi\"}}");

        StartupRunner.disablePasswordPromptInUiProfile(uiProfile);

        String saved = Files.readString(prefsFile);
        assertTrue(saved.contains("\"credentials_enable_service\":false"));
        assertTrue(saved.contains("\"password_manager_enabled\":false"));
        assertTrue(saved.contains("\"custom_flag\":true"));
        assertTrue(saved.contains("\"name\":\"ZeQi\""));
    }

    @Test
    void startupRunnerFallsBackToOsDefaultBrowserWhenAppWindowDisabled() {
        ZeQiRuntimeProperties props = new ZeQiRuntimeProperties();
        props.getBrowser().setUiAppWindow(false);

        List<String> winCmd = StartupRunner.buildUiLaunchCommand(
                "http://127.0.0.1:9527", props, Optional.empty(), "Windows 11"
        );
        assertEquals(List.of("cmd", "/c", "start", "", "http://127.0.0.1:9527"), winCmd);

        List<String> linuxCmd = StartupRunner.buildUiLaunchCommand(
                "http://127.0.0.1:9527", props, Optional.empty(), "Linux"
        );
        assertEquals(List.of("xdg-open", "http://127.0.0.1:9527"), linuxCmd);
    }

    @Test
    void startupRunnerSkipsBrowserAndPlaywrightInDesktopAndServerModes() throws Exception {
        for (String mode : List.of("desktop", "server")) {
            StartupRunner runner = new StartupRunner();
            PlaywrightManager pm = mock(PlaywrightManager.class);
            ZeQiRuntimeProperties props = new ZeQiRuntimeProperties();
            props.setRunMode(mode);

            injectField(runner, "playwrightManager", pm);
            injectField(runner, "runtimeProperties", props);
            injectField(runner, "backendPort", 9527);

            runner.run(new DefaultApplicationArguments());

            verifyNoInteractions(pm);
        }
    }

    private static void injectField(Object target, String fieldName, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(fieldName);
        f.setAccessible(true);
        f.set(target, value);
    }
}
