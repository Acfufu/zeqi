package com.zeqi.application.init;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zeqi.application.scoring.service.JobTrackService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Only fresh databases receive the bundled page settings; upgrades retain user data. */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
public class DefaultPageConfigInitializer implements CommandLineRunner {
    private static final List<String> TABLES = List.of(
            "boss_config", "liepin_config", "job51_config", "zhilian_config", "ai", "boss_blacklist");
    private static final List<String> OLD_BOSS_DEMO_ROLES = List.of("大模型", "Python", "Golang", "Java");
    private static final String OLD_BOSS_DEMO = "[\"大模型\",\"Python\",\"Golang\",\"Java\"]";
    private static final Map<String, String> OLD_DEMO_KEYWORDS = Map.of(
            "boss_config", OLD_BOSS_DEMO,
            "liepin_config", OLD_BOSS_DEMO,
            "job51_config", "[\"java\", \"python\", \"go\", \"golang\", \"大模型\", \"软件工程师\"]",
            "zhilian_config", "[\"大模型\",\"Java\",\"Python\",\"Golang\"]");
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final JobTrackService jobTrackService;

    @Override
    @Transactional
    public void run(String... args) throws Exception {
        jdbc.execute("CREATE TABLE IF NOT EXISTS default_page_config_seed (id INTEGER PRIMARY KEY)");
        if (jdbc.queryForObject("SELECT COUNT(*) FROM default_page_config_seed WHERE id = 1", Integer.class) > 0) {
            retireLegacyDemoOnce();
            return;
        }
        boolean fresh = true;
        for (String table : TABLES) {
            if (jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class) > 0) {
                fresh = false;
            }
        }
        if (fresh) {
            Map<String, List<Map<String, Object>>> defaults;
            try (var input = new ClassPathResource("defaults/page-config.json").getInputStream()) {
                defaults = objectMapper.readValue(input, new TypeReference<>() {});
            }
            if (!defaults.keySet().equals(Set.copyOf(TABLES))) {
                throw new IllegalStateException("默认页面配置的表范围不正确");
            }
            for (String table : TABLES) {
                var columns = columnsOf(table);
                for (Map<String, Object> row : defaults.get(table)) {
                    if (row.isEmpty() || !columns.containsAll(row.keySet())
                            || row.keySet().stream().anyMatch(k -> !k.matches("[a-z_]+"))) {
                        throw new IllegalStateException("默认页面配置字段不正确: " + table);
                    }
                    var names = List.copyOf(row.keySet());
                    String placeholders = String.join(",", java.util.Collections.nCopies(names.size(), "?"));
                    jdbc.update("INSERT INTO " + table + " (" + String.join(",", names)
                            + ") VALUES (" + placeholders + ")", names.stream().map(row::get).toArray());
                }
            }
            log.info("已加载默认页面配置（四个平台、AI内容、Boss黑名单）");
        } else {
            log.info("检测到已有页面配置，保留用户设置，不加载项目默认值");
        }
        // Remember even skipped installations, so a deliberately cleared blacklist stays empty.
        jdbc.update("INSERT INTO default_page_config_seed (id) VALUES (1), (2)");
    }

    private void retireLegacyDemoOnce() {
        // Mark the migration in the same transaction as its changes.
        if (jdbc.update("INSERT OR IGNORE INTO default_page_config_seed (id) VALUES (2)") != 1) return;
        Set<String> demoColumns = Set.of("keywords", "created_at", "updated_at");
        if (!columnsOf("boss_config").containsAll(demoColumns)) return;
        int matchingBossConfigs = jdbc.queryForObject("""
                SELECT COUNT(*) FROM boss_config WHERE keywords = ? AND created_at = updated_at
                """, Integer.class, OLD_BOSS_DEMO);
        if (matchingBossConfigs != 1 || !jobTrackService.retireUnusedDefaultDemo(OLD_BOSS_DEMO_ROLES)) return;
        for (Map.Entry<String, String> entry : OLD_DEMO_KEYWORDS.entrySet()) {
            if (!columnsOf(entry.getKey()).containsAll(demoColumns)) continue;
            jdbc.update("UPDATE " + entry.getKey() + " SET keywords = '[]' WHERE keywords = ? AND created_at = updated_at",
                    entry.getValue());
        }
        log.info("已移除未使用的出厂示例求职方向");
    }

    private Set<String> columnsOf(String table) {
        return Set.copyOf(jdbc.query("PRAGMA table_info(" + table + ")", (rs, index) -> rs.getString("name")));
    }
}
