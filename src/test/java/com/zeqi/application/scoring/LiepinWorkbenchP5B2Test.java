package com.zeqi.application.scoring;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.zeqi.application.entity.LiepinEntity;
import com.zeqi.application.mapper.LiepinMapper;
import com.zeqi.application.mapper.LiepinOptionMapper;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.platform.LiepinPlatformJobAdapter;
import com.zeqi.application.scoring.service.JobChangeLogService;
import com.zeqi.application.scoring.service.PreScreenScoringService;
import com.zeqi.application.scoring.service.ScoringSchemaInitializer;
import com.zeqi.application.service.BossService;
import com.zeqi.application.service.LiepinService;
import com.zeqi.worker.liepin.Liepin;
import com.zeqi.worker.liepin.LiepinConfig;
import com.zeqi.worker.scheduler.PlatformMonitorCoordinator;
import com.microsoft.playwright.Page;
import org.apache.ibatis.mapping.Environment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.sqlite.SQLiteDataSource;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Phase 5-B2（猎聘接入统一决策工作台 + 纯采集默认模式 + JSON 富字段解析 + 观测异动 + 预算隔离）核心单元测试。
 */
class LiepinWorkbenchP5B2Test {
    @Test
    void observationUsesLongShortIdAliasOnlyWithMatchingJobEvidence() {
        LiepinMapper mapper = mock(LiepinMapper.class);
        LiepinService service = new LiepinService(null, null, mapper, null);
        LiepinEntity existing = new LiepinEntity();
        existing.setJobId(8756715L);
        existing.setJobTitle("供应链主管");
        existing.setCompName("云程商贸");
        when(mapper.selectList(any())).thenReturn(List.of(existing));

        LiepinEntity alias = new LiepinEntity();
        alias.setJobId(218756715L);
        alias.setJobTitle("供应链主管");
        var matched = service.upsertObservedJob(alias, null, false);
        assertFalse(matched.isNew());
        assertEquals(existing.getJobId(), matched.entity().getJobId());
        assertEquals(218756715L, alias.getJobId());
        verify(mapper, never()).insert(any(LiepinEntity.class));

        LiepinEntity other = new LiepinEntity();
        other.setJobId(228756715L);
        other.setJobTitle("平面设计师");
        other.setCompName("维度工作室");
        assertTrue(service.upsertObservedJob(other, null, false).isNew());
        verify(mapper).insert(other);
    }


    @TempDir
    Path tempDir;

    @Test
    void parseSearchApiJsonExtractsRichMetadataLabelsDistrictAndUrl() {
        String sampleJson = """
                {
                  "flag": 1,
                  "data": {
                    "data": {
                      "jobCardList": [
                        {
                          "job": {
                            "jobId": 68901234,
                            "title": "资深 Java 后端架构师",
                            "link": "//www.liepin.com/job/1968901234.shtml",
                            "salary": "25-40k·15薪",
                            "dq": "上海-浦东新区",
                            "requireEduLevel": "本科",
                            "requireWorkYears": "5-10年",
                            "refreshTime": "20261127103000",
                            "labels": ["Java", "分布式架构", "年终奖", "双休"]
                          },
                          "comp": {
                            "compId": 99012,
                            "compName": "星图智算科技有限公司",
                            "compIndustry": "互联网",
                            "compScale": "500-999人",
                            "compStage": "C轮"
                          },
                          "recruiter": {
                            "recruiterId": "R8821",
                            "recruiterName": "陈先生",
                            "recruiterTitle": "技术招聘负责人",
                            "imId": "IM998877",
                            "activeText": "今日活跃"
                          }
                        }
                      ]
                    }
                  }
                }
                """;

        List<LiepinEntity> parsed = Liepin.parseSearchApiJson(sampleJson);
        assertEquals(1, parsed.size());
        LiepinEntity job = parsed.get(0);
        assertEquals(68901234L, job.getJobId());
        assertEquals("资深 Java 后端架构师", job.getJobTitle());
        assertEquals("https://www.liepin.com/job/1968901234.shtml", job.getJobLink());
        assertEquals("25-40k·15薪", job.getJobSalaryText());
        assertEquals("上海-浦东新区", job.getJobArea());
        assertEquals("浦东新区", job.getBusinessDistrict());
        assertEquals("本科", job.getJobEduReq());
        assertEquals("5-10年", job.getJobExpReq());
        assertEquals("星图智算科技有限公司", job.getCompName());
        assertEquals("互联网", job.getCompIndustry());
        assertEquals("500-999人", job.getCompScale());
        assertEquals("C轮", job.getFinancingStage());
        assertEquals("陈先生", job.getHrName());
        assertEquals("技术招聘负责人", job.getHrTitle());
        assertEquals("今日活跃", job.getHrActiveStatus());

        assertNotNull(job.getJobLabels());
        assertTrue(job.getJobLabels().startsWith("["), "猎聘标签应以 JSON 数组格式存储");
        List<String> labels = PreScreenScoringService.parseStringList(job.getJobLabels());
        assertTrue(labels.contains("Java"));
        assertTrue(labels.contains("双休"));
    }

    @Test
    void liepinPlatformCapabilitiesAndConfigDefaultsEnforceCollectOnlySafety() {
        LiepinPlatformJobAdapter adapter = new LiepinPlatformJobAdapter(null, null);
        var cap = adapter.capabilities();
        assertEquals(ScoringModels.PLATFORM_LIEPIN, cap.getPlatform());
        assertEquals("QUICK_CHAT", cap.getDeliveryMode());
        assertTrue(cap.isScoringEnabled());
        assertTrue(cap.isSupportsMonitor());
        assertTrue(cap.isSupportsSingleDeliver());
        assertTrue(cap.isSupportsDetailFetch());
        assertTrue(cap.isHasHrActiveStatus());
        assertFalse(cap.isSupportsImageResume());

        LiepinConfig cfg = new LiepinConfig();
        assertEquals(Boolean.FALSE, cfg.getAutoDeliver(), "猎聘默认必须为安全纯采集模式");
        assertEquals(Boolean.FALSE, cfg.getMonitorEnabled());
        assertEquals(30, cfg.getMonitorIntervalMinutes());
        assertEquals(40, cfg.getMonitorMaxScan());
        assertEquals(30, cfg.getDailyDeliverLimit());

        // 双保险校验：已保存开启自动沟通时，显式请求纯采集(false)绝不能自动沟通
        cfg.setAutoDeliver(Boolean.TRUE);
        assertFalse(Liepin.resolveEffectiveAutoDeliver(cfg, Boolean.FALSE));
        assertTrue(Liepin.resolveEffectiveAutoDeliver(cfg, Boolean.TRUE));
        assertTrue(Liepin.resolveEffectiveAutoDeliver(cfg, null));

        // 已保存关闭自动沟通时，显式传入 true 也不得越权开启
        cfg.setAutoDeliver(Boolean.FALSE);
        assertFalse(Liepin.resolveEffectiveAutoDeliver(cfg, Boolean.TRUE));
    }

    @Test
    void serviceUpsertUsesStrictJobIdAndPreservesUnknownDeliveryTime() {
        LiepinMapper mapper = mock(LiepinMapper.class);
        List<LiepinEntity> inserted = new ArrayList<>();
        when(mapper.selectById(any())).thenReturn(null);
        when(mapper.insert(any(LiepinEntity.class))).thenAnswer(inv -> {
            inserted.add(inv.getArgument(0));
            return 1;
        });

        LiepinService service = new LiepinService(null, null, mapper, null);

        LiepinEntity jobA = new LiepinEntity();
        jobA.setJobId(1001L);
        jobA.setJobTitle("后端架构师");
        jobA.setCompName("星图智算");
        jobA.setJobSalaryText("25-35k");

        LiepinEntity jobB = new LiepinEntity();
        jobB.setJobId(1002L);
        jobB.setJobTitle("后端架构师");
        jobB.setCompName("星图智算");
        jobB.setJobSalaryText("30-45k");

        var resA = service.upsertObservedJob(jobA, "架构师", false);
        var resB = service.upsertObservedJob(jobB, "架构师", false);

        assertTrue(resA.isNew());
        assertTrue(resB.isNew());
        assertEquals(2, inserted.size(), "不同 job_id 的同公司同名岗位必须各自独立入库");
        assertNull(resA.entity().getLastDetailFetchedAt(), "列表入库不得提前占用详情抓取日预算");

        // syncAlreadyDelivered 同步官网历史「继续聊」时绝不写入今天 delivered_at
        LiepinEntity existing = new LiepinEntity();
        existing.setJobId(3001L);
        existing.setCreateTime(LocalDateTime.now().minusDays(3));
        when(mapper.selectById(3001L)).thenReturn(existing);
        List<LiepinEntity> updatedRows = new ArrayList<>();
        when(mapper.updateById(any(LiepinEntity.class))).thenAnswer(inv -> {
            updatedRows.add(inv.getArgument(0));
            return 1;
        });
        service.syncAlreadyDelivered(3001L);
        assertEquals(1, updatedRows.size());
        assertEquals(1, updatedRows.get(0).getDelivered());
        assertEquals("已投递", updatedRows.get(0).getDeliveryStatus());
        assertNull(updatedRows.get(0).getDeliveredAt(), "同步官网历史「继续聊」不得写入今日 delivered_at 占用新沟通额度");
        assertEquals(1, updatedRows.get(0).getDeliveredAtUnknown());
    }

    @Test
    void activeHoursSupportsUnicodeDashesAndFailsClosedOnInvalidInputAndSalaryParsesLegacyFormats() {
        // 活跃时段兼容全角短破折号/波浪号/中文「至」，非法配置保守静默（false）
        assertTrue(PlatformMonitorCoordinator.isWithinActiveHours("09:00–21:00", LocalTime.of(10, 30)));
        assertFalse(PlatformMonitorCoordinator.isWithinActiveHours("09:00–21:00", LocalTime.of(22, 15)));
        assertTrue(PlatformMonitorCoordinator.isWithinActiveHours("9:00至21:00", LocalTime.of(12, 0)));
        assertTrue(PlatformMonitorCoordinator.isWithinActiveHours("09:00~21:00", LocalTime.of(20, 59)));
        assertFalse(PlatformMonitorCoordinator.isWithinActiveHours("bad-hours", LocalTime.of(12, 0)),
                "无法解析的活跃时段字符串必须保守静默，不得全天放行");

        // 兼容旧版猎聘薪资格式：20k-30k·14月、20k至30k·15薪，且不误伤 8000-15000元/月
        BossService.SalaryInfo s1 = BossService.parseSalary("20k-30k·14月");
        assertNotNull(s1);
        assertEquals(20, s1.minK);
        assertEquals(30, s1.maxK);
        assertEquals(14, s1.months);

        BossService.SalaryInfo s2 = BossService.parseSalary("20k至30k·15薪");
        assertNotNull(s2);
        assertEquals(20, s2.minK);
        assertEquals(30, s2.maxK);
        assertEquals(15, s2.months);

        BossService.SalaryInfo s3 = BossService.parseSalary("8000-15000元/月");
        assertNotNull(s3);
        assertEquals(8, s3.minK);
        assertEquals(15, s3.maxK);
        assertEquals(12, s3.months);
    }

    @Test
    void sqliteSchemaInitializerBackfillsLegacyDeliveredAtIdempotentlyAcrossDateFormats() throws Exception {
        DataSource ds = createSqliteDataSource(tempDir.resolve("liepin_legacy_delivered.db"));
        String todaySpace = java.time.LocalDate.now() + " 08:30:00";
        String todayIso = java.time.LocalDate.now() + "T09:15:00";
        String todayStart = java.time.LocalDate.now() + " 00:00:00";
        try (Connection conn = ds.getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("""
                    CREATE TABLE liepin_data (
                        job_id BIGINT PRIMARY KEY,
                        job_title VARCHAR(200),
                        comp_name VARCHAR(200),
                        delivered INTEGER DEFAULT 0,
                        delivery_status TEXT DEFAULT '未投递',
                        delivered_at TEXT,
                        create_time DATETIME,
                        update_time DATETIME
                    )
                    """);
            stmt.execute("CREATE TABLE liepin_config (id INTEGER PRIMARY KEY AUTOINCREMENT, keywords TEXT, city TEXT, salary_code TEXT)");
            // 模拟旧库升级：delivered=1 但 delivery_status 仍为默认「未投递」且 delivered_at 为空，update_time 为今日空格格式
            stmt.execute("INSERT INTO liepin_data (job_id, job_title, comp_name, delivered, update_time) " +
                    "VALUES (5001, '架构师A', '测试公司', 1, '" + todaySpace + "')");
            // 第二条已是今日 ISO 'T' 格式
            stmt.execute("INSERT INTO liepin_data (job_id, job_title, comp_name, delivered, delivery_status, delivered_at) " +
                    "VALUES (5002, '架构师B', '测试公司', 1, '已投递', '" + todayIso + "')");
            // 第三条是官网历史同步（delivered=1 但 delivered_at=NULL 且 update_time=NULL，绝不应计入今日）
            stmt.execute("INSERT INTO liepin_data (job_id, job_title, comp_name, delivered, delivery_status) " +
                    "VALUES (5003, '架构师C', '测试公司', 1, '已投递')");
        }
        new ScoringSchemaInitializer(ds).ensureSchema();

        try (Connection conn = ds.getConnection(); Statement stmt = conn.createStatement()) {
            String countSql = "SELECT COUNT(*) FROM liepin_data " +
                    "WHERE (delivery_status = '已投递' OR delivered = 1) AND delivered_at IS NOT NULL " +
                    "AND REPLACE(CAST(delivered_at AS TEXT), 'T', ' ') >= '" + todayStart + "'";
            try (var rs = stmt.executeQuery(countSql)) {
                assertTrue(rs.next());
                assertEquals(2, rs.getInt(1), "今日空格格式回填记录与 ISO T 格式记录均应准确计入，且历史无时间同步记录不占今日额度");
            }
        }
    }

    @Test
    void liepinChangeDetectionAndPreScreenScoringWorkEndToEnd() throws Exception {
        DataSource ds = createSqliteDataSource(tempDir.resolve("liepin_p5b2.db"));
        try (Connection conn = ds.getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("""
                    CREATE TABLE liepin_data (
                        job_id BIGINT PRIMARY KEY,
                        job_title VARCHAR(200),
                        job_link VARCHAR(300),
                        job_salary_text VARCHAR(100),
                        job_area VARCHAR(100),
                        job_edu_req VARCHAR(50),
                        job_exp_req VARCHAR(50),
                        comp_name VARCHAR(200),
                        comp_industry VARCHAR(100),
                        comp_scale VARCHAR(50),
                        delivered INTEGER DEFAULT 0,
                        create_time DATETIME,
                        update_time DATETIME
                    )
                    """);
            stmt.execute("CREATE TABLE liepin_config (id INTEGER PRIMARY KEY AUTOINCREMENT, keywords TEXT, city TEXT, salary_code TEXT)");
        }
        new ScoringSchemaInitializer(ds).ensureSchema();

        JobChangeLogService changeLogService = new JobChangeLogService(ds);

        LiepinEntity before = new LiepinEntity();
        before.setJobId(778899L);
        before.setJobTitle("Java 技术专家");
        before.setCompName("星图智算");
        before.setJobSalaryText("20-30k");
        before.setJobArea("上海-浦东新区");
        before.setBusinessDistrict("浦东新区");
        before.setJobExpReq("5-10年");
        before.setJobEduReq("本科");

        LiepinEntity after = new LiepinEntity();
        after.setJobId(778899L);
        after.setJobTitle("Java 技术专家");
        after.setCompName("星图智算");
        after.setJobSalaryText("28-40k·15薪");
        after.setJobArea("上海-浦东新区");
        after.setBusinessDistrict("浦东新区");
        after.setJobExpReq("5-10年");
        after.setJobEduReq("本科");
        after.setCompIndustry("互联网");
        after.setCompScale("500-999人");
        after.setFinancingStage("C轮");
        after.setJobDescription("主导 Java / Spring Boot 分布式核心交易系统架构演进");
        after.setJobLabels("[\"Java\",\"Spring Boot\",\"双休\"]");

        var changes = changeLogService.detectAndRecordChanges(
                ScoringModels.PLATFORM_LIEPIN,
                LiepinPlatformJobAdapter.toCanonical(before).toScoringView(),
                LiepinPlatformJobAdapter.toCanonical(after).toScoringView(),
                LocalDateTime.now()
        );
        assertFalse(changes.isEmpty());
        assertEquals(ScoringModels.PLATFORM_LIEPIN, changes.get(0).getPlatform());
        assertEquals(JobChangeLogService.TYPE_SALARY_UP, changes.get(0).getChangeType());

        // 异动记录按平台严格隔离
        assertEquals(1, changeLogService.loadRecentChangesFeed(ScoringModels.PLATFORM_LIEPIN, 7, 10).size());
        assertTrue(changeLogService.loadRecentChangesFeed(ScoringModels.PLATFORM_ZHILIAN, 7, 10).isEmpty());

        // 验证多平台薪资解析与 10 维规则预筛可无缝运行在猎聘岗位上
        LiepinService.SalaryInfo sal = LiepinService.parseSalary("28-40k·15薪");
        assertNotNull(sal);
        assertEquals(28, sal.minK);
        assertEquals(40, sal.maxK);
        assertEquals(15, sal.months);

        ScoringModels.PreferenceProfileDto profile = ScoringModels.PreferenceProfileDto.builder()
                .homeCity("上海")
                .preferredDistricts(List.of("浦东新区"))
                .targetRoles(List.of("Java", "技术专家"))
                .coreSkills(List.of("Java", "Spring Boot"))
                .expectedSalaryMinK(25)
                .expectedSalaryMaxK(40)
                .hardFloorSalaryK(18)
                .weights(ScoringModels.defaultPresets().get(0).getWeights())
                .hardVetoRules(ScoringModels.HardVetoRules.builder().build())
                .build();

        PreScreenScoringService scoringService = new PreScreenScoringService(null, null);
        var eval = scoringService.evaluateSingleJob(
                ScoringModels.PLATFORM_LIEPIN,
                LiepinPlatformJobAdapter.toCanonical(after).toScoringView(),
                profile,
                Set.of(),
                Set.of(),
                Set.of(),
                null,
                List.of(),
                LocalDateTime.now()
        );
        assertNotNull(eval);
        assertEquals(ScoringModels.PLATFORM_LIEPIN, eval.getPlatform());
        assertTrue(eval.getTotalScore() >= 70.0, "匹配良好的猎聘岗位应得到高规则分，实际=" + eval.getTotalScore());

        // 校验单岗聊一聊在收到停止信号时绝不发起导航或回写已投
        LiepinService mockService = mock(LiepinService.class);
        Page mockPage = mock(Page.class);
        Liepin worker = new Liepin();
        worker.setLiepinService(mockService);
        worker.setPage(mockPage);
        worker.setConfig(new LiepinConfig());
        worker.setShouldStopCallback(() -> true);

        after.setJobLink("https://www.liepin.com/job/778899.shtml");
        var res = worker.deliverSingleJob(after);
        assertFalse(res.success());
        verify(mockPage, never()).navigate(anyString(), any());
        verify(mockService, never()).markDelivered(anyLong());
    }

    @Test
    void parseSearchApiJsonSupports2026ImShowTextChattedAndCleansCompanyIntroduce() {
        String sampleJson = """
                {
                  "flag": 1,
                  "data": {
                    "data": {
                      "jobCardList": [
                        {
                          "job": {
                            "jobId": 86948371,
                            "title": "AI运营专家",
                            "link": "//www.liepin.com/job/1986948371.shtml",
                            "salary": "10-15k",
                            "dq": "南宁-青秀区",
                            "labels": ["AIGC", "电商运营"]
                          },
                          "comp": {
                            "compId": 10086,
                            "compName": "邕城智创科技有限公司"
                          },
                          "recruiter": {
                            "recruiterId": "R1",
                            "recruiterName": "林女士",
                            "imShowText": "2小时前在线",
                            "imStatus": true,
                            "chatted": true
                          }
                        }
                      ]
                    }
                  }
                }
                """;
        List<LiepinEntity> parsed = Liepin.parseSearchApiJson(sampleJson);
        assertEquals(1, parsed.size());
        assertEquals("2小时前在线", parsed.get(0).getHrActiveStatus());
        assertEquals("已投递", parsed.get(0).getDeliveryStatus());
        assertEquals("专注AI商业化与跨境电商解决方案",
                Liepin.cleanCompanyIntroduce("公司简介\n专注AI商业化与跨境电商解决方案 查看全部"));
    }

    @Test
    void detailDescriptionDropsHeadingOnlyButKeepsRealContent() {
        assertNull(Liepin.cleanJobDescription(" 职位描述\n岗位职责： "));
        assertEquals("负责电商短视频制作、发布与后续数据分析",
                Liepin.cleanJobDescription("职位描述\n岗位职责：负责电商短视频制作、发布与后续数据分析"));
    }

    @Test
    void sqliteInsertPreservesExplicitJobIdUnderGlobalAutoIdTypeMergesLabelsAndSeedsCityOptions() throws Exception {
        DataSource ds = createSqliteDataSource(tempDir.resolve("liepin_idtype_input.db"));
        MybatisConfiguration configuration = new MybatisConfiguration(
                new Environment("test", new SpringManagedTransactionFactory(), ds));
        GlobalConfig globalConfig = new GlobalConfig();
        GlobalConfig.DbConfig dbConfig = new GlobalConfig.DbConfig();
        dbConfig.setIdType(IdType.AUTO);
        globalConfig.setDbConfig(dbConfig);
        GlobalConfigUtils.setGlobalConfig(configuration, globalConfig);
        configuration.addMapper(LiepinMapper.class);
        configuration.addMapper(LiepinOptionMapper.class);
        SqlSessionTemplate sql = new SqlSessionTemplate(new MybatisSqlSessionFactoryBuilder().build(configuration));
        LiepinMapper mapper = sql.getMapper(LiepinMapper.class);

        LiepinService svc = new LiepinService(null, sql.getMapper(LiepinOptionMapper.class), mapper, ds);
        svc.ensureTableExists();
        new ScoringSchemaInitializer(ds).ensureSchema();

        // 1. 验证 ensureLiepinCityOptions 幂等补齐南宁等省会编码
        svc.ensureLiepinCityOptions();
        try (Connection conn = ds.getConnection(); Statement stmt = conn.createStatement();
             var rs = stmt.executeQuery("SELECT code FROM liepin_option WHERE type = 'city' AND name = '南宁'")) {
            assertTrue(rs.next(), "应自动补齐南宁城市编码");
            assertEquals("110020", rs.getString(1));
        }
        try (Connection conn = ds.getConnection(); Statement stmt = conn.createStatement()) {
            stmt.executeUpdate("UPDATE liepin_option SET name = '南宁市' WHERE type = 'city' AND code = '110020'");
            svc.ensureLiepinCityOptions();
            try (var rs = stmt.executeQuery("SELECT COUNT(*) FROM liepin_option WHERE type = 'city' AND code = '110020'")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
            }
            stmt.executeUpdate("INSERT INTO liepin_option (type, name, code) VALUES ('city', '南宁', '110020')");
        }
        assertEquals("南宁市", svc.getNameByTypeAndCode("city", "110020"), "旧库同码记录应稳定读取最早一条");

        // 2. 验证全局 IdType.AUTO 下，SQLite BIGINT PRIMARY KEY 插入后 jobId 绝不被 rowid=1 覆写
        LiepinEntity incoming = new LiepinEntity();
        incoming.setJobId(86948371L);
        incoming.setJobTitle("AI运营");
        incoming.setCompName("邕城智创");
        incoming.setJobArea("南宁-青秀区");
        incoming.setJobLabels("[\"AIGC\",\"电商\"]");
        incoming.setHrActiveStatus("2小时前在线");

        var insertRes = svc.upsertObservedJob(incoming, "ai", false);
        assertTrue(insertRes.isNew());
        assertEquals(86948371L, insertRes.entity().getJobId(),
                "LiepinEntity 必须使用 IdType.INPUT，绝不能被 SQLite rowid(1) 覆写内存 jobId");
        LocalDateTime initialUpdateTime = mapper.selectById(86948371L).getUpdateTime();
        assertNotNull(initialUpdateTime);

        // 3. 验证详情回填精准命中原 jobId、合并福利标签且不污染 update_time
        svc.updateDetailFields(86948371L, "负责AI内容工作流搭建与电商转化提升", "青秀区民族大道", "专注AI应用", "[\"年终奖金\",\"双休\"]");
        LiepinEntity enriched = mapper.selectById(86948371L);
        assertNotNull(enriched);
        assertEquals("负责AI内容工作流搭建与电商转化提升", enriched.getJobDescription());
        assertEquals("青秀区民族大道", enriched.getCompanyAddress());
        assertEquals("专注AI应用", enriched.getIntroduce());
        assertNotNull(enriched.getLastDetailFetchedAt());
        List<String> mergedLabels = PreScreenScoringService.parseStringList(enriched.getJobLabels());
        assertTrue(mergedLabels.containsAll(List.of("AIGC", "电商", "年终奖金", "双休")),
                "详情福利标签应与列表技能标签合并，实际=" + mergedLabels);
        assertEquals(initialUpdateTime, enriched.getUpdateTime(), "详情补抓绝不能篡改 update_time");

        // 4. 验证监控复扫不污染 update_time，且同步历史 chatted 状态不占用今日额度
        LiepinEntity rescan = new LiepinEntity();
        rescan.setJobId(86948371L);
        rescan.setJobTitle("AI运营");
        rescan.setJobLabels("[\"AIGC\",\"电商\",\"视频剪辑\",\"内容策划\",\"数据分析\"]");
        rescan.setDeliveryStatus("已投递");
        svc.upsertObservedJob(rescan, "ai视频", false);
        LiepinEntity afterRescan = mapper.selectById(86948371L);
        assertEquals(2, afterRescan.getSeenCount());
        assertEquals(initialUpdateTime, afterRescan.getUpdateTime(), "监控复扫绝不能篡改 update_time");
        assertTrue(PreScreenScoringService.parseStringList(afterRescan.getJobLabels())
                .containsAll(List.of("AIGC", "双休", "视频剪辑")));
        assertEquals(1, afterRescan.getDelivered());
        assertEquals(1, afterRescan.getDeliveredAtUnknown());
        assertNull(afterRescan.getDeliveredAt());
    }

    private DataSource createSqliteDataSource(Path dbPath) {
        SQLiteDataSource ds = new SQLiteDataSource();
        ds.setUrl("jdbc:sqlite:" + dbPath.toAbsolutePath());
        return ds;
    }
}
