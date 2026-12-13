package com.zeqi.application.diagnostics;

import com.zeqi.application.config.ZeQiRuntimeProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.info.BuildProperties;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;

import static com.zeqi.application.diagnostics.DiagnosticMode.*;
import static org.junit.jupiter.api.Assertions.*;

class DiagnosticModeTest {
    @TempDir Path root;

    private BrowserDiagnosticsService start(String version) {
        var properties = new Properties();
        properties.setProperty("version", version);
        var service = new BrowserDiagnosticsService(null, Optional.of(new BuildProperties(properties)));
        var runtime = new ZeQiRuntimeProperties();
        runtime.setDataDir(root.toString());
        service.restoreHistory(runtime);
        return service;
    }

    @Test
    void onlyBetaDefaultsToDetailed() {
        assertEquals(DETAILED, start("1.1.10-beta.3").mode());
        for (String version : new String[]{"1.1.10", "1.1.10+beta", "1.1.10-rc.1", "", "beta"}) {
            assertEquals(BASIC, start(version).mode());
        }
        assertEquals(BASIC, new BrowserDiagnosticsService(null, Optional.empty()).mode());
    }

    @Test
    void stableNeverInheritsDetailedModeOrProgressFromBeta() throws Exception {
        var beta = start("1.1.10-beta.3");
        beta.setMode(BASIC);
        beta.setMode(DETAILED);
        for (int i = 0; i < 350; i++) {
            beta.record("51job", "DELIVER_DIAG", "INFO", "JOB51_RECEIPT_WAIT", "detail", Map.of("index", i));
        }
        var file = root.resolve("diagnostics/delivery-history.json");
        assertFalse(Files.exists(file));
        beta.flushHistory();
        assertEquals(300, start("1.1.10-beta.4").getEventCount());
        var stable = start("1.1.10");
        assertEquals(BASIC, stable.mode());
        assertEquals(0, stable.getEventCount());
        stable.record("51job", "LOGIN_DIAG", "WARN", "JOB51_LOGIN_API_ERR", "detail", Map.of());
        stable.record("51job", "DELIVER_DIAG", "WARN", "BATCH_ITEM_TIMEOUT", "detail",
                Map.of("elapsedMs", 123, "pagePath", "detail"));
        assertEquals(1, stable.getEventCount());
        var event = stable.getRecentEvents(1).getFirst();
        assertFalse(event.summary().contains("detail"));
        assertEquals(Map.of("elapsedMs", 123L), event.meta());
        stable.flushHistory();
        assertFalse(Files.readString(file).contains("JOB51_RECEIPT_WAIT"));
        stable.setMode(DETAILED);
        assertTrue(stable.isDetailedEnabled());
        assertEquals(BASIC, stable.startupMode());
        assertEquals(BASIC, start("1.1.10").mode());
    }

    @Test
    void offPersistsAndSuppressesWritesEvenOnBeta() throws Exception {
        var service = start("1.1.10");
        service.setMode(OFF);
        service.record("boss", "AUTH_TRANSITION", "WARN", "SESSION_LOST", "test", Map.of());
        service.flushHistory();
        assertEquals(0, service.getEventCount());
        assertFalse(Files.exists(root.resolve("diagnostics/delivery-history.json")));
        service.setMode(DETAILED);
        assertEquals(OFF, service.startupMode());
        assertEquals(OFF, start("1.1.10-beta.3").mode());
        service.setMode(BASIC);
        assertEquals(BASIC, start("1.1.10-beta.3").mode());
    }
}
