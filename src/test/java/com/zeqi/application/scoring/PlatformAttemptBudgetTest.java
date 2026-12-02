package com.zeqi.application.scoring;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.zeqi.application.mapper.LiepinMapper;
import com.zeqi.application.mapper.ZhilianJobDataMapper;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.service.ScoringSchemaInitializer;
import com.zeqi.application.service.LiepinService;
import com.zeqi.application.service.PlatformRiskCooldown;
import com.zeqi.application.service.ZhilianService;
import org.apache.ibatis.mapping.Environment;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.sqlite.SQLiteDataSource;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.*;

class PlatformAttemptBudgetTest {
    @TempDir Path tempDir;
    private SQLiteDataSource dataSource;
    private JdbcTemplate jdbc;
    private SqlSessionTemplate sql;

    @BeforeEach
    void initializeDatabase() {
        dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("attempts.db").toAbsolutePath());
        MybatisConfiguration configuration = new MybatisConfiguration(
                new Environment("test", new SpringManagedTransactionFactory(), dataSource));
        configuration.addMapper(LiepinMapper.class);
        configuration.addMapper(ZhilianJobDataMapper.class);
        sql = new SqlSessionTemplate(new MybatisSqlSessionFactoryBuilder().build(configuration));
        jdbc = new JdbcTemplate(dataSource);
        liepin().ensureTableExists();
        zhilian().ensureZhilianDataTableExists();
        migrate();
    }

    @Test
    void unconfirmedDeliveryUsesTheLastSlotAcrossServiceRestarts() {
        String timestamp = LocalDate.now().atTime(8, 30).toString();
        for (int id = 1; id < 30; id++) {
            jdbc.update("INSERT INTO liepin_data (job_id, delivered, update_time) VALUES (?, 1, ?)", id, timestamp);
            jdbc.update("INSERT INTO zhilian_data (id, delivery_status, update_time) VALUES (?, '已投递', ?)", id, timestamp);
        }
        migrate();

        assertEquals(29, liepin().countTodayDeliverAttempts());
        assertEquals(29, zhilian().countTodayDeliverAttempts());
        assertTrue(liepin().reserveDeliverAttempt(30));
        assertTrue(zhilian().reserveDeliverAttempt(30));
        assertFalse(liepin().reserveDeliverAttempt(30));
        assertFalse(zhilian().reserveDeliverAttempt(30));
        assertEquals(30, liepin().countTodayDeliverAttempts());
        assertEquals(30, zhilian().countTodayDeliverAttempts());
        assertEquals(29, liepin().countTodayDeliveredJobs());
        assertEquals(29, zhilian().countTodayDeliveredJobs());
    }

    @Test
    void repeatedDetailsOnTheSameJobConsumeSeparateSlotsAfterRestart() {
        String timestamp = LocalDate.now().atTime(8, 30).toString();
        jdbc.update("INSERT INTO liepin_data (job_id, last_detail_fetched_at) VALUES (1, ?)", timestamp);
        jdbc.update("INSERT INTO zhilian_data (id, last_detail_fetched_at) VALUES (1, ?)", timestamp);

        assertTrue(liepin().reserveDetailAttempt(3));
        assertTrue(zhilian().reserveDetailAttempt(3));
        liepin().touchDetailAttempted(1L);
        zhilian().touchDetailAttempted(1L);
        assertTrue(liepin().reserveDetailAttempt(3));
        assertTrue(zhilian().reserveDetailAttempt(3));
        assertFalse(liepin().reserveDetailAttempt(3));
        assertFalse(zhilian().reserveDetailAttempt(3));
        assertEquals(3, liepin().countTodayDetailFetches());
        assertEquals(3, zhilian().countTodayDetailFetches());
    }

    @Test
    void riskCooldownSurvivesRestartAndIsScopedToThePlatform() {
        var pausedAt = Instant.parse("2026-12-02T06:00:00Z");
        var beforeExpiry = pausedAt.plus(24, ChronoUnit.HOURS).minusMillis(1);
        new PlatformRiskCooldown(dataSource).recordPause(ScoringModels.PLATFORM_BOSS, pausedAt);
        migrate();

        var reopened = new PlatformRiskCooldown(dataSource);
        reopened.recordPause(ScoringModels.PLATFORM_BOSS, pausedAt.minus(1, ChronoUnit.HOURS));
        assertTrue(reopened.isActive(ScoringModels.PLATFORM_BOSS, beforeExpiry));
        assertFalse(reopened.isActive(ScoringModels.PLATFORM_JOB51, beforeExpiry));
        assertFalse(reopened.isActive(ScoringModels.PLATFORM_BOSS, beforeExpiry.plusMillis(1)));
    }

    @Test
    void repeatedMigrationDoesNotInventDeliveryTimeForSyncedHistory() {
        jdbc.update("INSERT INTO liepin_data (job_id) VALUES (1)");
        jdbc.update("INSERT INTO zhilian_data (id) VALUES (1)");
        liepin().syncAlreadyDelivered(1L);
        zhilian().syncAlreadyDeliveredById(1L);

        migrate();
        migrate();

        assertNull(liepin().getLiepinJobById(1L).getDeliveredAt());
        assertNull(zhilian().getZhilianJobById(1L).getDeliveredAt());
        assertEquals(0, liepin().countTodayDeliveredJobs());
        assertEquals(0, zhilian().countTodayDeliveredJobs());

        liepin().markDelivered(1L);
        zhilian().markDeliveredById(1L);
        assertEquals(0, liepin().getLiepinJobById(1L).getDeliveredAtUnknown());
        assertEquals(0, zhilian().getZhilianJobById(1L).getDeliveredAtUnknown());
        assertEquals(1, liepin().countTodayDeliveredJobs());
        assertEquals(1, zhilian().countTodayDeliveredJobs());
    }

    private void migrate() {
        new ScoringSchemaInitializer(dataSource).ensureSchema();
    }

    private LiepinService liepin() {
        return new LiepinService(null, null, sql.getMapper(LiepinMapper.class), dataSource);
    }

    private ZhilianService zhilian() {
        return new ZhilianService(null, null, sql.getMapper(ZhilianJobDataMapper.class), dataSource);
    }
}
