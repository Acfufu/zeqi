package com.zeqi.application.diagnostics;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zeqi.application.diagnostics.BrowserDiagnosticsService.DiagnosticEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.*;

/** 跨启动只保留固定事件类型和统计字段，绝不序列化原始摘要、页面内容或凭证。由事件队列锁串行调用。 */
final class DeliveryHistory {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int LIMIT = 300;
    private static final long RETENTION = Duration.ofDays(3).toMillis();
    private static final Set<String> PLATFORMS = Set.of("boss", "zhilian", "liepin", "51job", "wpin");
    private static final Set<String> COUNTERS = Set.of("index", "elapsedMs", "total", "processed", "success",
            "skipped", "failed", "consecutiveFailures", "matchedLocal", "unmatchedLocal", "deliveryBackfilled",
            "fetched", "feedbackItems", "talkDelivered", "talkChatOnly", "mergedCount", "parsedItems");
    private static final Set<String> CODES = Set.of(
            "BATCH_ITEM_START", "BATCH_ITEM_SUCCESS", "BATCH_ITEM_SKIPPED", "BATCH_ITEM_FAILED",
            "BATCH_ITEM_UNCONFIRMED", "BATCH_DELIVER_COMPLETED", "BATCH_DELIVER_CIRCUIT_BROKEN",
            "BATCH_DELIVER_STOPPED", "BATCH_STOP_REQUESTED", "BATCH_ITEM_TIMEOUT",
            "JOB51_DETAIL_OPEN", "JOB51_APPLY_START", "JOB51_RECEIPT_WAIT", "JOB51_PAGE_CHANGED",
            "JOB51_RESPONSE_UNAVAILABLE", "JOB51_APPLY_EXTERNAL_APPLY", "JOB51_APPLY_CONFIRMED_SUCCESS",
            "JOB51_APPLY_UNCONFIRMED", "JOB51_APPLY_BLOCKED", "JOB51_APPLY_EXCEPTION",
            "JOB51_APPLY_NO_BUTTON", "JOB51_APPLY_ALREADY_APPLIED", "JOB51_APPLY_WRONG_JOB_PAGE",
            "JOB51_APPLY_EXPLICIT_FAILURE", "ZHILIAN_APPLY_CONTINUE_CHAT_SKIP", "ZHILIAN_APPLY_NO_BUTTON",
            "ZHILIAN_APPLY_BLOCKED", "ZHILIAN_APPLY_ALREADY_APPLIED", "ZHILIAN_APPLY_UNCONFIRMED",
            "ZHILIAN_APPLY_CONFIRMED_SUCCESS", "ZHILIAN_APPLY_EXCEPTION", "ZHILIAN_APPLY_DETAIL_MISMATCH",
            "COMM_INGEST_SUMMARY", "ZHILIAN_COMM_SYNC_SUCCESS", "ZHILIAN_COMM_SYNC_MISSING_LIST",
            "ZHILIAN_COMM_SYNC_UNPARSED", "JOB51_COMM_SYNC_SUCCESS", "JOB51_COMM_SYNC_MISSING_LIST");
    record Entry(long epochMillis, String platform, String category, String level, String code, Map<String,Object> meta) {}

    private final Path file;
    private final Deque<Entry> entries = new ArrayDeque<>();

    DeliveryHistory(Path root) {
        file = root.resolve("diagnostics").resolve("delivery-history.json");
    }

    private static Entry filtered(Entry raw, long now) {
        if (raw == null || raw.epochMillis() < now - RETENTION || raw.epochMillis() > now
                || raw.platform() == null || !PLATFORMS.contains(raw.platform())
                || raw.code() == null || !CODES.contains(raw.code())
                || !("DELIVER_DIAG".equals(raw.category()) || "COMM_SYNC_DIAG".equals(raw.category()))) return null;
        Map<String,Object> counts = new LinkedHashMap<>();
        if (raw.meta() != null) {
            raw.meta().forEach((key, value) -> {
                if (COUNTERS.contains(key) && value instanceof Number number
                        && number.longValue() >= 0 && number.longValue() <= 86_400_000) {
                    counts.put(key, number.longValue());
                }
            });
        }
        return new Entry(raw.epochMillis(), raw.platform(), raw.category(),
                "WARN".equals(raw.level()) ? "WARN" : "INFO", raw.code(), Map.copyOf(counts));
    }

    private boolean safeDirectory() {
        for (Path dir = file.getParent(); dir != null; dir = dir.getParent()) {
            if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return false;
        }
        return true;
    }

    List<Entry> read() {
        try {
            if (!safeDirectory() || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(file) > 512 * 1024) return List.of();
            long now = System.currentTimeMillis();
            Entry[] prior = JSON.readValue(Files.readAllBytes(file), Entry[].class);
            for (Entry raw : prior) {
                Entry entry = filtered(raw, now);
                if (entry == null) continue;
                if (entries.size() >= LIMIT) entries.removeFirst();
                entries.addLast(entry);
            }
            if (entries.size() != prior.length) save();
        } catch (IOException | RuntimeException ignored) {
            // 异常或不可写的诊断目录不能阻断启动。
        }
        return List.copyOf(entries);
    }

    void append(DiagnosticEvent event) {
        try {
            long now = System.currentTimeMillis();
            Entry entry = filtered(new Entry(event.epochMillis(), event.platform(), event.category(),
                    event.level(), event.code(), event.meta()), now);
            if (entry == null) return;
            while (!entries.isEmpty() && (entries.size() >= LIMIT || entries.getFirst().epochMillis() < now - RETENTION)) {
                entries.removeFirst();
            }
            entries.addLast(entry);
            save();
        } catch (IOException | RuntimeException ignored) {
            // 磁盘不可用时仍保留内存事件。
        }
    }

    private void save() throws IOException {
        if (!safeDirectory() || Files.isSymbolicLink(file)) return;
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), "history-", ".tmp");
        try {
            Files.write(temp, JSON.writeValueAsBytes(entries));
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
