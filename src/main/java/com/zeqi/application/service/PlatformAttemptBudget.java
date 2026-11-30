package com.zeqi.application.service;

import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.util.function.LongSupplier;

final class PlatformAttemptBudget {

    enum Kind { DELIVERY, DETAIL }

    private PlatformAttemptBudget() {}

    static long count(DataSource dataSource, String platform, Kind kind, LocalDate day, LongSupplier legacyCount) {
        Long stored = read(new JdbcTemplate(dataSource), platform, kind, day);
        return stored == null ? legacyCount.getAsLong() : stored;
    }

    static boolean reserve(DataSource dataSource, String platform, Kind kind, LocalDate day,
                           long limit, LongSupplier legacyCount) {
        if (limit <= 0) return false;
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        Long used = read(jdbc, platform, kind, day);
        if (used == null) {
            // Seed existing usage once. Later confirmations describe attempts already counted here.
            jdbc.update("""
                    INSERT INTO platform_attempt_budget (platform, kind, day, attempts) VALUES (?, ?, ?, ?)
                    ON CONFLICT(platform, kind, day) DO NOTHING
                    """, platform, kind.name(), day.toString(), legacyCount.getAsLong());
        } else if (used >= limit) {
            return false;
        }
        return jdbc.update("""
                UPDATE platform_attempt_budget SET attempts = attempts + 1
                WHERE platform = ? AND kind = ? AND day = ? AND attempts < ?
                """, platform, kind.name(), day.toString(), limit) == 1;
    }

    private static Long read(JdbcTemplate jdbc, String platform, Kind kind, LocalDate day) {
        return jdbc.query("SELECT attempts FROM platform_attempt_budget WHERE platform = ? AND kind = ? AND day = ?",
                rs -> rs.next() ? rs.getLong(1) : null, platform, kind.name(), day.toString());
    }
}
