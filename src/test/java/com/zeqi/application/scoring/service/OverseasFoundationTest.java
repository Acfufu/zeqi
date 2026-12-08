package com.zeqi.application.scoring.service;

import com.zeqi.application.entity.BossJobDataEntity;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.dto.ScoringModels.PreferenceProfileDto;
import com.zeqi.application.scoring.entity.JobEvaluationEntity;
import com.zeqi.application.service.BossService;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class OverseasFoundationTest {

    @Test
    void foreignCurrencyNeverParsedAsRmbAndSupportsOpenEndedDomesticFormats() {
        // 外币绝不被误解析为人民币月薪 K
        assertEquals("USD", BossService.detectForeignCurrency("$3000-5000/月"));
        assertEquals("USD", BossService.detectForeignCurrency("US$3000-5000/月"));
        assertEquals("ZAR", BossService.detectForeignCurrency("30,000-40,000 ZAR/月"));
        assertNull(BossService.parseMonthlySalaryRange("30,000-40,000 ZAR/月"));
        assertNotNull(BossService.parseMonthlySalaryRange("CNY 20,000-30,000/月"));
        assertEquals("USD", BossService.detectForeignCurrency("USD 4K-6K"));
        assertEquals("EUR", BossService.detectForeignCurrency("€3500-4500/月"));
        assertEquals("SGD", BossService.detectForeignCurrency("S$4500-6000"));
        assertEquals("HKD", BossService.detectForeignCurrency("HK$25000-35000"));
        assertEquals("AED", BossService.detectForeignCurrency("15000-20000迪拉姆"));
        assertEquals("GBP", BossService.detectForeignCurrency("£40000/年"));
        assertNull(BossService.detectForeignCurrency("20000以上/月"));
        assertNull(BossService.detectForeignCurrency("15-25K·14薪"));

        assertNull(BossService.parseMonthlySalaryRange("$3000-5000/月"));
        assertNull(BossService.parseMonthlySalaryRange("USD 3K-5K"));
        assertNull(BossService.parseMonthlySalaryRange("S$5000-7000/月"));
        assertNull(BossService.parseMonthlySalaryRange("HK$30000/月"));
        assertNull(BossService.parseSalary("$3000-5000/月"));

        // 结构化多币种展示仍可提取原币种数值，且 RMB 字段严格为 null
        var fx = BossService.parseSalaryWithCurrency("$3000-5000/月");
        assertNotNull(fx);
        assertTrue(fx.isForeignCurrency());
        assertEquals("USD", fx.currency());
        assertEquals(3000.0, fx.minAmount());
        assertEquals(5000.0, fx.maxAmount());
        assertNull(fx.rmbMonthlyMinK());

        // 国内及外聘网常见单边下限与中文区间格式
        var r1 = BossService.parseMonthlySalaryRange("20000以上/月");
        assertNotNull(r1);
        assertEquals(20.0, r1.minK());
        assertEquals(20.0, r1.maxK());

        var r2 = BossService.parseMonthlySalaryRange("10000~20000/月");
        assertNotNull(r2);
        assertEquals(10.0, r2.minK());
        assertEquals(20.0, r2.maxK());

        var r3 = BossService.parseMonthlySalaryRange("15K以上");
        assertNotNull(r3);
        assertEquals(15.0, r3.minK());
        assertEquals(15.0, r3.maxK());
    }

    @Test
    void overseasLocationProtectedInScoringAndIsolatedFromDomesticGeoMap() {
        assertTrue(OverseasLocationCatalog.isOverseasLocation("柬埔寨·金边", null));
        assertTrue(OverseasLocationCatalog.isOverseasLocation("阿联酋-迪拜", null));
        assertTrue(OverseasLocationCatalog.isOverseasLocation("Singapore", null));
        assertFalse(OverseasLocationCatalog.isOverseasLocation("上海·浦东新区", "张江高科技园区"));

        // 1. GeoLocationService 遇到海外地点立即返回 PRECISION_NONE，不落国内默认城中心
        GeoLocationService geoService = new GeoLocationService(null, null, null);
        assertEquals("德国", OverseasLocationCatalog.extractRegionLabel("德国", "新加坡区域团队"));
        assertEquals("欧洲", OverseasLocationCatalog.extractContinent("德国", "新加坡区域团队"));
        assertFalse(OverseasLocationCatalog.isOverseasLocation("上海欧洲城", "闵行区欧洲城"));
        BossJobDataEntity domesticJob = new BossJobDataEntity();
        domesticJob.setLocation("上海市");
        domesticJob.setCompanyAddress("闵行区欧洲城");
        domesticJob.setLongitude(121.42);
        domesticJob.setLatitude(31.21);
        assertEquals(GeoLocationService.PRECISION_EXACT, geoService.resolveForJob(domesticJob, Map.of()).precision());
        BossJobDataEntity overseasJob = new BossJobDataEntity();
        overseasJob.setId(1L);
        overseasJob.setLocation("柬埔寨·金边");
        overseasJob.setCompanyAddress("金边市工业园");
        GeoLocationService.ResolvedGeo resolved = geoService.resolveForJob(overseasJob, Map.of());
        assertEquals(GeoLocationService.PRECISION_NONE, resolved.precision());
        assertNull(resolved.longitude());
        assertNull(resolved.latitude());

        // 2. PreScreenScoringService 对海外岗位的 location_fit 保护
        PreScreenScoringService scoring = new PreScreenScoringService(null, null);
        overseasJob.setJobName("驻外财务经理");
        overseasJob.setCompanyName("中资出海制造集团");
        overseasJob.setSalary("20000~30000/月");
        overseasJob.setJobDescription("负责东南亚子公司财务核算与税务合规，提供正规工作签证、包食宿、境外商业保险与往返机票。");
        overseasJob.setFirstSeenAt(LocalDateTime.now());
        overseasJob.setLastSeenAt(LocalDateTime.now());

        // 用户仅填国内常驻城市“上海” -> location_fit 标为 UNKNOWN，不被错误扣至 26 分
        PreferenceProfileDto domesticProfile = PreferenceProfileDto.builder()
                .homeCity("上海")
                .targetRoles(List.of("财务经理"))
                .coreSkills(List.of("财务核算", "税务"))
                .weights(ScoringModels.defaultPresets().get(0).getWeights())
                .build();
        JobEvaluationEntity evalDomestic = scoring.evaluateSingleJob(
                ScoringModels.PLATFORM_WPIN, overseasJob, domesticProfile,
                Set.of(), Set.of(), Set.of(), null, List.of(), LocalDateTime.now());
        assertTrue(evalDomestic.getDimensionScoresJson().contains("\"key\":\"location_fit\",\"axis\":\"SUBJECTIVE\",\"status\":\"UNKNOWN\"")
                || evalDomestic.getDimensionScoresJson().contains("\"status\":\"UNKNOWN\""));

        // 用户配置了“东南亚”意向 -> location_fit 高分命中
        PreferenceProfileDto overseasProfile = PreferenceProfileDto.builder()
                .homeCity("东南亚")
                .targetRoles(List.of("财务经理"))
                .coreSkills(List.of("财务核算", "税务"))
                .weights(ScoringModels.defaultPresets().get(0).getWeights())
                .build();
        JobEvaluationEntity evalOverseas = scoring.evaluateSingleJob(
                ScoringModels.PLATFORM_WPIN, overseasJob, overseasProfile,
                Set.of(), Set.of(), Set.of(), null, List.of(), LocalDateTime.now());
        assertTrue(evalOverseas.getDimensionScoresJson().contains("命中海外/驻外意向"));
    }

    @Test
    void detectsZeroKeyOverseasRiskRedLinesAndPersistsOptionalVisibility() {
        var tags = OverseasRiskTagDetector.detect(
                "高薪出国推广专员",
                "某出海团队",
                "不限经验，月入5万高薪无门槛，需先交办签费3000元及保证金，入职后统一保管护照。",
                "",
                true
        );
        List<String> codes = tags.stream().map(OverseasRiskTagDetector.OverseasRiskTag::code).toList();
        assertTrue(codes.contains(OverseasRiskTagDetector.TAG_FEE_OR_DEPOSIT));
        assertTrue(codes.contains(OverseasRiskTagDetector.TAG_PASSPORT_HOLD));
        assertTrue(codes.contains(OverseasRiskTagDetector.TAG_HIGH_PAY_NO_BARRIER));
        assertTrue(codes.contains(OverseasRiskTagDetector.TAG_VERIFY_COMPLIANCE));
        var compliant = OverseasRiskTagDetector.detect(
                "驻外工程师", "示例公司", "本岗位不收中介费，不扣押护照。培训费由公司承担。", "", true);
        assertFalse(compliant.stream().anyMatch(tag -> "HIGH".equals(tag.severity())));
        var deposit = OverseasRiskTagDetector.detect(
                "驻外工程师", "示例公司", "先缴纳押金，且不退保证金。", "", true);
        assertTrue(deposit.stream().anyMatch(tag -> OverseasRiskTagDetector.TAG_FEE_OR_DEPOSIT.equals(tag.code())));

        // 拓展平台按需显隐：默认空数组，开启后包含 wpin，关闭后清空
        OptionalPlatformVisibilityService vis = new OptionalPlatformVisibilityService(null, null);
        assertTrue(vis.getEnabledOptionalPlatforms().isEmpty());
        assertEquals(List.of(ScoringModels.PLATFORM_WPIN), vis.toggleOptionalPlatform("wpin", true));
        assertTrue(vis.isOptionalPlatformEnabled("wpin"));
        assertTrue(vis.toggleOptionalPlatform("wpin", false).isEmpty());
    }
}
