package com.zeqi.application.scoring;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.zeqi.application.entity.AiEntity;
import com.zeqi.application.mapper.AiMapper;
import com.zeqi.application.mapper.ConfigMapper;
import com.zeqi.application.scoring.dto.ScoringModels.PreferenceProfileDto;
import com.zeqi.application.scoring.entity.JobTrackEntity;
import com.zeqi.application.scoring.mapper.JobTrackMapper;
import com.zeqi.application.scoring.mapper.UserPreferenceProfileMapper;
import com.zeqi.application.scoring.service.JobTrackService;
import com.zeqi.application.scoring.service.PreferenceProfileService;
import com.zeqi.application.scoring.service.ScoringSchemaInitializer;
import com.zeqi.application.service.AiService;
import com.zeqi.application.service.ConfigService;
import com.zaxxer.hikari.HikariDataSource;
import org.apache.ibatis.mapping.Environment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 首次空库冷启动并发初始化回归测试：
 * 模拟首页启动瞬间 /api/overview/summary、/api/scoring/offers/badge-summary、/api/tracks 等接口
 * 并发触发偏好档案/默认轨道/AI 配置首次引导写入，验证在 Hikari(pool=5) + SQLite WAL 环境下
 * 不会发生 SQLITE_BUSY（HTTP 500），且每张表只写入 1 条默认引导记录。
 */
class ColdStartBootstrapConcurrencyTest {

    @TempDir
    Path tempDir;

    private HikariDataSource openPooledSqlite(Path dbFile) {
        HikariDataSource ds = new HikariDataSource();
        ds.setJdbcUrl("jdbc:sqlite:" + dbFile + "?busy_timeout=5000&journal_mode=WAL");
        ds.setMaximumPoolSize(5);
        ds.setMinimumIdle(1);
        return ds;
    }

    private void initBaseTables(JdbcTemplate jdbc) {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS ai (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    introduce TEXT,
                    prompt TEXT,
                    created_at TEXT,
                    updated_at TEXT
                )
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS config (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    config_key TEXT UNIQUE,
                    config_value TEXT,
                    config_type TEXT,
                    category TEXT,
                    description TEXT,
                    created_at TEXT,
                    updated_at TEXT
                )
                """);
    }

    @Test
    void concurrentColdStartProfileTrackAndAiBootstrapNeverHitsSqliteBusyOrDuplicates() throws Exception {
        for (int round = 0; round < 3; round++) {
            Path dbFile = tempDir.resolve("cold-start-" + round + ".db");
            try (HikariDataSource ds = openPooledSqlite(dbFile)) {
                JdbcTemplate jdbc = new JdbcTemplate(ds);
                initBaseTables(jdbc);
                new ScoringSchemaInitializer(ds).ensureSchema();

                MybatisConfiguration cfg = new MybatisConfiguration(
                        new Environment("test", new SpringManagedTransactionFactory(), ds));
                cfg.setMapUnderscoreToCamelCase(true);
                cfg.addMapper(UserPreferenceProfileMapper.class);
                cfg.addMapper(JobTrackMapper.class);
                cfg.addMapper(AiMapper.class);
                cfg.addMapper(ConfigMapper.class);

                SqlSessionTemplate sql = new SqlSessionTemplate(new MybatisSqlSessionFactoryBuilder().build(cfg));
                UserPreferenceProfileMapper profileMapper = sql.getMapper(UserPreferenceProfileMapper.class);
                JobTrackMapper trackMapper = sql.getMapper(JobTrackMapper.class);
                AiMapper aiMapper = sql.getMapper(AiMapper.class);
                ConfigMapper configMapper = sql.getMapper(ConfigMapper.class);
                DataSourceTransactionManager txManager = new DataSourceTransactionManager(ds);

                ConfigService configService = new ConfigService(configMapper, null, null, null, null);
                ReflectionTestUtils.setField(configService, "transactionManager", txManager);

                AiService aiService = new AiService(configService, aiMapper);
                ReflectionTestUtils.setField(aiService, "transactionManager", txManager);

                PreferenceProfileService profileService = new PreferenceProfileService(profileMapper, aiService, null);
                ReflectionTestUtils.setField(profileService, "transactionManager", txManager);

                JobTrackService trackService = new JobTrackService(trackMapper, profileService);
                ReflectionTestUtils.setField(trackService, "transactionManager", txManager);

                int profileCallers = 4;
                int trackCallers = 4;
                int aiCallers = 2;
                int totalThreads = profileCallers + trackCallers + aiCallers;

                CountDownLatch ready = new CountDownLatch(totalThreads);
                CountDownLatch go = new CountDownLatch(1);
                ExecutorService pool = Executors.newFixedThreadPool(totalThreads);
                try {
                    List<Future<PreferenceProfileDto>> profileFutures = new ArrayList<>();
                    List<Future<JobTrackEntity>> trackFutures = new ArrayList<>();
                    List<Future<AiEntity>> aiFutures = new ArrayList<>();

                    for (int i = 0; i < profileCallers; i++) {
                        profileFutures.add(pool.submit(() -> {
                            ready.countDown();
                            assertTrue(go.await(5, TimeUnit.SECONDS));
                            return profileService.getOrCreateActiveProfile();
                        }));
                    }
                    for (int i = 0; i < trackCallers; i++) {
                        trackFutures.add(pool.submit(() -> {
                            ready.countDown();
                            assertTrue(go.await(5, TimeUnit.SECONDS));
                            return trackService.ensureDefaultTrackExists();
                        }));
                    }
                    for (int i = 0; i < aiCallers; i++) {
                        aiFutures.add(pool.submit(() -> {
                            ready.countDown();
                            assertTrue(go.await(5, TimeUnit.SECONDS));
                            return aiService.getAiConfig();
                        }));
                    }

                    assertTrue(ready.await(5, TimeUnit.SECONDS));
                    go.countDown();

                    List<Long> profileIds = new ArrayList<>();
                    for (Future<PreferenceProfileDto> f : profileFutures) {
                        PreferenceProfileDto dto = f.get(15, TimeUnit.SECONDS);
                        assertNotNull(dto);
                        assertNotNull(dto.getId());
                        profileIds.add(dto.getId());
                    }

                    List<Long> trackIds = new ArrayList<>();
                    for (Future<JobTrackEntity> f : trackFutures) {
                        JobTrackEntity entity = f.get(15, TimeUnit.SECONDS);
                        assertNotNull(entity);
                        assertNotNull(entity.getId());
                        assertNotNull(entity.getProfileId());
                        trackIds.add(entity.getId());
                        profileIds.add(entity.getProfileId());
                    }

                    List<Long> aiIds = new ArrayList<>();
                    for (Future<AiEntity> f : aiFutures) {
                        AiEntity entity = f.get(15, TimeUnit.SECONDS);
                        assertNotNull(entity);
                        assertNotNull(entity.getId());
                        aiIds.add(entity.getId());
                    }

                    assertEquals(1, Set.copyOf(profileIds).size(), "并发首次引导应返回同一条默认偏好档案");
                    assertEquals(1, Set.copyOf(trackIds).size(), "并发首次引导应返回同一条默认求职岗位");
                    assertEquals(1, Set.copyOf(aiIds).size(), "并发首次引导应返回同一条默认 AI 配置");

                    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM user_preference_profile", Integer.class),
                            "user_preference_profile 仅应存在 1 条引导记录");
                    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM job_track", Integer.class),
                            "job_track 仅应存在 1 条默认轨道记录");
                    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM ai", Integer.class),
                            "ai 表仅应存在 1 条默认引导记录");
                } finally {
                    pool.shutdownNow();
                }
            }
        }
    }

    @Test
    void concurrentProfileAiAndConfigWritesSerializeCleanlyWithoutSqliteBusy() throws Exception {
        Path dbFile = tempDir.resolve("concurrent-writes.db");
        try (HikariDataSource ds = openPooledSqlite(dbFile)) {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            initBaseTables(jdbc);
            new ScoringSchemaInitializer(ds).ensureSchema();

            MybatisConfiguration cfg = new MybatisConfiguration(
                    new Environment("test", new SpringManagedTransactionFactory(), ds));
            cfg.setMapUnderscoreToCamelCase(true);
            cfg.addMapper(UserPreferenceProfileMapper.class);
            cfg.addMapper(AiMapper.class);
            cfg.addMapper(ConfigMapper.class);

            SqlSessionTemplate sql = new SqlSessionTemplate(new MybatisSqlSessionFactoryBuilder().build(cfg));
            UserPreferenceProfileMapper profileMapper = sql.getMapper(UserPreferenceProfileMapper.class);
            AiMapper aiMapper = sql.getMapper(AiMapper.class);
            ConfigMapper configMapper = sql.getMapper(ConfigMapper.class);
            DataSourceTransactionManager txManager = new DataSourceTransactionManager(ds);

            ConfigService configService = new ConfigService(configMapper, null, null, null, null);
            ReflectionTestUtils.setField(configService, "transactionManager", txManager);

            AiService aiService = new AiService(configService, aiMapper);
            ReflectionTestUtils.setField(aiService, "transactionManager", txManager);

            PreferenceProfileService profileService = new PreferenceProfileService(profileMapper, aiService, null);
            ReflectionTestUtils.setField(profileService, "transactionManager", txManager);

            // 先冷启动初始化
            PreferenceProfileDto initial = profileService.getOrCreateActiveProfile();
            assertNotNull(initial.getId());

            int writers = 9;
            CountDownLatch ready = new CountDownLatch(writers);
            CountDownLatch go = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(writers);
            try {
                List<Callable<String>> tasks = new ArrayList<>();
                for (int i = 0; i < 3; i++) {
                    final int idx = i;
                    tasks.add(() -> {
                        ready.countDown();
                        assertTrue(go.await(5, TimeUnit.SECONDS));
                        PreferenceProfileDto req = PreferenceProfileDto.builder()
                                .targetRoles(List.of("岗位方向" + idx))
                                .homeCity("上海")
                                .build();
                        var out = profileService.saveProfile(req);
                        assertNotNull(out.profile().getScoringRevision());
                        return "profile-" + idx;
                    });
                }
                for (int i = 0; i < 3; i++) {
                    final int idx = i;
                    tasks.add(() -> {
                        ready.countDown();
                        assertTrue(go.await(5, TimeUnit.SECONDS));
                        AiEntity saved = aiService.saveOrUpdateAiConfig("简介" + idx, "提示词" + idx);
                        assertNotNull(saved.getId());
                        return "ai-" + idx;
                    });
                }
                for (int i = 0; i < 3; i++) {
                    final int idx = i;
                    tasks.add(() -> {
                        ready.countDown();
                        assertTrue(go.await(5, TimeUnit.SECONDS));
                        int n = configService.batchUpdateConfigs(Map.of(
                                "CUSTOM_KEY_" + idx, "val-" + idx,
                                "SHARED_KEY", "latest-" + idx
                        ));
                        assertEquals(2, n);
                        return "cfg-" + idx;
                    });
                }

                List<Future<String>> futures = tasks.stream().map(pool::submit).collect(Collectors.toList());
                assertTrue(ready.await(5, TimeUnit.SECONDS));
                go.countDown();

                for (Future<String> f : futures) {
                    assertNotNull(f.get(15, TimeUnit.SECONDS));
                }

                PreferenceProfileDto latest = profileService.getOrCreateActiveProfile();
                assertEquals(4L, latest.getScoringRevision(), "初始 revision=1 加 3 次并发保存后应精确递增为 4");
                assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM user_preference_profile", Integer.class));
                assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM ai", Integer.class));
                assertEquals(4, jdbc.queryForObject("SELECT COUNT(*) FROM config", Integer.class));
            } finally {
                pool.shutdownNow();
            }
        }
    }
}
