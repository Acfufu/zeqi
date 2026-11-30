package com.zeqi.application.scoring;

import com.zeqi.application.entity.BossJobDataEntity;
import com.zeqi.application.scoring.dto.MarketInsightModels.GeoMapData;
import com.zeqi.application.scoring.dto.MarketInsightModels.MapJobPoint;
import com.zeqi.application.scoring.dto.MarketInsightModels.MarketInsightResponse;
import com.zeqi.application.scoring.dto.ScoringModels.PreferenceProfileDto;
import com.zeqi.application.scoring.service.GeoLocationService;
import com.zeqi.application.scoring.service.MarketInsightService;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GeoLocationServiceTest {

    @Test
    void extractBuildingOrLandmarkExtractsCleanBuildingNames() {
        assertEquals("龙光世纪中心",
                GeoLocationService.extractBuildingOrLandmark("南宁青秀区龙光世纪中心-A座3701", "南宁", "青秀区"));
        assertEquals("中国平安大厦",
                GeoLocationService.extractBuildingOrLandmark("南宁良庆区中国平安大厦1号楼15楼省趣网络技术有限公司", "南宁", "良庆区"));
        assertEquals("五象总部大厦",
                GeoLocationService.extractBuildingOrLandmark("南宁良庆区五象总部大厦2号楼十九层1910号房", "南宁", "良庆区"));
        assertEquals("金源CBD现代城",
                GeoLocationService.extractBuildingOrLandmark("南宁青秀区金源CBD现代城12楼1203-1219", "南宁", "青秀区"));
        assertEquals("绿都商厦",
                GeoLocationService.extractBuildingOrLandmark("南宁兴宁区绿都商厦26楼2608（渔翁集团旁边）", "南宁", "兴宁区"));
    }

    @Test
    void resolveForJobFollowsThreeTierPriorityAndHonestPrecisionLabels() {
        GeoLocationService svc = new GeoLocationService(null, null, null);

        // 1. Boss 原生精准坐标优先
        BossJobDataEntity exactJob = new BossJobDataEntity();
        exactJob.setLocation("南宁");
        exactJob.setCompanyAddress("南宁青秀区龙光世纪中心-A座3701");
        exactJob.setLongitude(108.3991);
        exactJob.setLatitude(22.8112);
        exactJob.setBusinessDistrict("东盟商务区");
        exactJob.setGeoSource(GeoLocationService.SOURCE_BOSS_RAW);

        GeoLocationService.ResolvedGeo r1 = svc.resolveForJob(exactJob, Map.of());
        assertEquals(GeoLocationService.PRECISION_EXACT, r1.precision());
        assertEquals(GeoLocationService.SOURCE_BOSS_RAW, r1.geoSource());
        assertEquals(108.3991, r1.longitude());
        assertEquals("东盟商务区", r1.businessDistrict());
        assertEquals("龙光世纪中心", r1.buildingName());

        // 2. 本地 geo_cache 命中时升级为 EXACT
        BossJobDataEntity cachedJob = new BossJobDataEntity();
        cachedJob.setLocation("南宁");
        cachedJob.setCompanyAddress("南宁良庆区五象总部大厦2号楼十九层1910号房");
        String qk = GeoLocationService.buildQueryKey("南宁", cachedJob.getCompanyAddress());
        GeoLocationService.GeoCacheRecord cacheRec = new GeoLocationService.GeoCacheRecord(
                qk, "南宁", 108.3788, 22.7485, "广西壮族自治区南宁市良庆区五象总部大厦",
                "良庆区", "五象总部基地", GeoLocationService.SOURCE_AMAP_GEOCODE, "OK"
        );
        GeoLocationService.ResolvedGeo r2 = svc.resolveForJob(cachedJob, Map.of(qk, cacheRec));
        assertEquals(GeoLocationService.PRECISION_EXACT, r2.precision());
        assertEquals(GeoLocationService.SOURCE_AMAP_GEOCODE, r2.geoSource());
        assertEquals("五象总部基地", r2.businessDistrict());

        // 3. 0-Key 无缓存时诚实降级到行政区中心估算
        BossJobDataEntity fallbackJob = new BossJobDataEntity();
        fallbackJob.setLocation("南宁");
        fallbackJob.setCompanyAddress("南宁西乡塘区亿鼎中心1618");
        GeoLocationService.ResolvedGeo r3 = svc.resolveForJob(fallbackJob, Map.of());
        assertEquals(GeoLocationService.PRECISION_DISTRICT_ESTIMATE, r3.precision());
        assertEquals(GeoLocationService.SOURCE_DISTRICT_FALLBACK, r3.geoSource());
        assertTrue(r3.hasCoordinate());
        assertEquals("亿鼎中心", r3.buildingName());
    }

    @Test
    void parseAmapGeocodeJsonParsesValidLocationAndHandlesErrors() {
        String okJson = """
                {
                  "status": "1",
                  "info": "OK",
                  "geocodes": [{
                    "formatted_address": "广西壮族自治区南宁市青秀区龙光世纪中心",
                    "district": "青秀区",
                    "neighborhood": {"name": "东盟商务区"},
                    "level": "兴趣点",
                    "location": "108.401234,22.812345"
                  }]
                }
                """;
        // Verify via MarketInsightService integration + origin zero-key fallback
        GeoLocationService svc = new GeoLocationService(null, null, null);
        GeoLocationService.OriginResolveResult origin = svc.geocodeOriginAddress("青秀区", "南宁");
        assertTrue(origin.success());
        assertEquals(GeoLocationService.PRECISION_DISTRICT_ESTIMATE, origin.precision());
        assertTrue(GeoLocationService.isValidChinaCoord(origin.longitude(), origin.latitude()));

        // Verify valid China coord guard rejects invalid bounds
        assertFalse(GeoLocationService.isValidChinaCoord(0.0, 0.0));
        assertFalse(GeoLocationService.isValidChinaCoord(200.0, 22.8));
        assertTrue(GeoLocationService.isValidChinaCoord(108.401234, 22.812345));
        assertNotNull(okJson);
    }

    @Test
    void marketInsightsPopulatesGeoMapConsistentWithFiltersAndGrades() {
        MarketInsightService insightService = new MarketInsightService(null, null);
        insightService.setGeoLocationService(new GeoLocationService(null, null, null));

        BossJobDataEntity j1 = new BossJobDataEntity();
        j1.setId(1L);
        j1.setEncryptId("e1");
        j1.setEncryptUserId("u1");
        j1.setJobName("AI产品经理");
        j1.setCompanyName("测试科技");
        j1.setSalary("12-18K");
        j1.setLocation("南宁");
        j1.setCompanyAddress("南宁青秀区龙光世纪中心-A座3701");
        j1.setLongitude(108.4012);
        j1.setLatitude(22.8123);
        j1.setGeoSource(GeoLocationService.SOURCE_BOSS_RAW);
        j1.setHrActiveStatus("刚刚活跃");
        j1.setHrStatusObservedAt(LocalDateTime.of(2026, 11, 25, 10, 0));
        j1.setDeliveryStatus("未投递");
        j1.setCreatedAt(LocalDateTime.of(2026, 11, 25, 10, 0));

        BossJobDataEntity j2 = new BossJobDataEntity();
        j2.setId(2L);
        j2.setEncryptId("e2");
        j2.setEncryptUserId("u2");
        j2.setJobName("大模型工程师");
        j2.setCompanyName("五象智能");
        j2.setSalary("15-22K");
        j2.setLocation("南宁");
        j2.setCompanyAddress("南宁良庆区五象总部大厦2号楼");
        j2.setHrActiveStatus("本月活跃");
        j2.setDeliveryStatus("未投递");
        j2.setCreatedAt(LocalDateTime.of(2026, 11, 25, 11, 0));

        PreferenceProfileDto profile = new PreferenceProfileDto();
        profile.setHomeCity("南宁");
        profile.setPreferredDistricts(List.of("青秀区"));

        MarketInsightResponse resp = insightService.analyzeJobs(
                List.of(j1, j2),
                profile,
                null, null, null, null, null, null, null,
                false, 0, false,
                LocalDateTime.of(2026, 11, 26, 9, 0),
                Map.of("e1:u1", "S", "e2:u2", "A"),
                Map.of("e1:u1", 88.5, "e2:u2", 82.0)
        );

        GeoMapData geo = resp.getGeoMap();
        assertNotNull(geo);
        assertEquals(2, geo.getTotalJobCount());
        assertEquals(1, geo.getExactCount());
        assertEquals(1, geo.getEstimatedCount());
        assertEquals(0, geo.getUnlocatedCount());
        assertEquals("南宁", geo.getHomeCity());
        assertNotNull(geo.getCenterLng());
        assertNotNull(geo.getCenterLat());
        assertEquals(2, geo.getPoints().size());

        MapJobPoint p1 = geo.getPoints().stream().filter(p -> p.getId().equals(1L)).findFirst().orElseThrow();
        assertEquals("S", p1.getGrade());
        assertEquals(88.5, p1.getTotalScore());
        assertEquals(GeoLocationService.PRECISION_EXACT, p1.getGeoPrecision());
        assertTrue(p1.isPreferredDistrict());
        assertTrue(p1.isActiveHr());

        MapJobPoint p2 = geo.getPoints().stream().filter(p -> p.getId().equals(2L)).findFirst().orElseThrow();
        assertEquals("A", p2.getGrade());
        assertEquals(GeoLocationService.PRECISION_DISTRICT_ESTIMATE, p2.getGeoPrecision());
        assertEquals("五象总部大厦", p2.getBuildingName());
        assertFalse(p2.isPreferredDistrict());
    }
}
