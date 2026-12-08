package com.zeqi.application.service;

import com.zeqi.worker.utils.CollectionLimitPolicy;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Service
@DependsOn("scoringSchemaInitializer")
public class PlatformRiskCooldown {
    private final JdbcTemplate jdbc;

    public PlatformRiskCooldown(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    public void recordPause(String platform, Instant pausedAt) {
        jdbc.update("""
                INSERT INTO platform_risk_cooldown (platform, last_paused_at_ms) VALUES (?, ?)
                ON CONFLICT(platform) DO UPDATE SET last_paused_at_ms =
                    MAX(platform_risk_cooldown.last_paused_at_ms, excluded.last_paused_at_ms)
                """, platform, pausedAt.toEpochMilli());
    }

    public boolean isActive(String platform, Instant now) {
        long cutoff = now.minus(CollectionLimitPolicy.RISK_COOLDOWN_HOURS, ChronoUnit.HOURS).toEpochMilli();
        return jdbc.query("""
                SELECT 1 FROM platform_risk_cooldown WHERE platform = ? AND last_paused_at_ms > ?
                """, rs -> {
                    return rs.next();
                }, platform, cutoff);
    }

    public void clear(String platform) {
        jdbc.update("DELETE FROM platform_risk_cooldown WHERE platform = ?", platform);
    }
}
