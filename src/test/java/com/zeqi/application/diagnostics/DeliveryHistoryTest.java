package com.zeqi.application.diagnostics;

import com.zeqi.application.config.ZeQiRuntimeProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DeliveryHistoryTest {
    @Test
    void restoreOnlyRecentWhitelistedEventsAndCounters(@TempDir Path root) throws Exception {
        var runtime = new ZeQiRuntimeProperties();
        runtime.setDataDir(root.toString());
        var first = new BrowserDiagnosticsService(null, DiagnosticMode.DETAILED);
        first.restoreHistory(runtime);
        first.record("51job", "LOGIN_DIAG", "INFO", "JOB51_LOGIN_ENV", "private-data", Map.of());
        first.record("51job", "DELIVER_DIAG", "INFO", "JOB51_RECEIPT_WAIT", "private-data",
                Map.of("index", 2, "path", "private-data", "total", "private-data"));
        var path = root.resolve("diagnostics/delivery-history.json");
        assertFalse(Files.exists(path));
        first.flushHistory();
        String json = Files.readString(path);
        assertFalse(json.contains("private-data"));
        var next = new BrowserDiagnosticsService(null, DiagnosticMode.DETAILED);
        next.restoreHistory(runtime);
        assertEquals(1, next.getEventCount());
        var prior = next.getRecentEvents(1).getFirst();
        assertEquals("JOB51_RECEIPT_WAIT", prior.code());
        assertEquals(Map.of("index", 2L), prior.meta());
        Files.writeString(path, json.replace(Long.toString(prior.epochMillis()), "1"));
        assertTrue(new DeliveryHistory(root).read().isEmpty());
        Files.writeString(path, "{broken");
        assertTrue(new DeliveryHistory(root).read().isEmpty());
        next.record("zhilian", "COMM_SYNC_DIAG", "INFO", "COMM_INGEST_SUMMARY", "同步", Map.of("matchedLocal", 2));
        next.flushHistory();
        assertTrue(new DeliveryHistory(root).read().stream().anyMatch(e -> e.code().equals("COMM_INGEST_SUMMARY")));
    }
}
