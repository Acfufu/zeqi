package com.zeqi.application.scoring.platform;

import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.service.BossService;
import com.zeqi.application.wpin.entity.WpinJobEntity;
import com.zeqi.application.wpin.mapper.WpinJobMapper;
import com.zeqi.application.wpin.service.WpinService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.LocalDateTime;
import java.util.*;

/**
 * M6：外聘网（wpin）第 6 平台适配器（跨境/出海免登录公开站，固定 EXTERNAL_LINK_ONLY）。
 * 严禁加入账号期望同步、站内聊天同步与商业平台登录检查。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WpinPlatformJobAdapter implements PlatformJobAdapter {

    private final WpinJobMapper wpinJobMapper;
    private final DataSource dataSource;

    @Autowired(required = false)
    private BossService bossService;

    private static final PlatformCapabilities CAPABILITIES = PlatformCapabilities.builder()
            .platform(ScoringModels.PLATFORM_WPIN)
            .displayName("外聘网")
            .shortLabel("外聘")
            .deliveryMode(PlatformCapabilities.DELIVERY_EXTERNAL_LINK_ONLY)
            .hasHrActiveStatus(false)
            .hasNativeGeoCoords(false)
            .supportsDetailFetch(true)
            .supportsImageResume(false)
            .supportsAutoDeliver(false)
            .supportsSingleDeliver(false)
            .supportsMonitor(true)
            .scoringEnabled(true)
            .requiresLogin(false)
            .supportsExpectationsSync(false)
            .overseas(true)
            .optInByDefault(true)
            .build();

    @Override
    public String platform() {
        return ScoringModels.PLATFORM_WPIN;
    }

    @Override
    public PlatformCapabilities capabilities() {
        return CAPABILITIES;
    }

    @Override
    public List<CanonicalJob> listAllJobs() {
        if (wpinJobMapper == null) return Collections.emptyList();
        List<WpinJobEntity> rows = wpinJobMapper.selectList(null);
        List<CanonicalJob> out = new ArrayList<>(rows.size());
        for (WpinJobEntity row : rows) {
            out.add(toCanonical(row));
        }
        return out;
    }

    @Override
    public CanonicalJob getJobById(Long id) {
        if (wpinJobMapper == null || id == null) return null;
        return toCanonical(wpinJobMapper.selectById(id));
    }

    @Override
    public boolean updateObservationStatus(Long id, String status) {
        return SqlPlatformTableHelper.updateObservationStatus(dataSource, "wpin_data", "id", id, status);
    }

    @Override
    public int refreshObservationStaleness(int warnDays) {
        return SqlPlatformTableHelper.refreshObservationStaleness(dataSource, "wpin_data", warnDays);
    }

    @Override
    public boolean updateGeoFields(Long id, Double longitude, Double latitude, String businessDistrict, String geoSource) {
        // 海外地点不写国内高德经纬度
        return false;
    }

    @Override
    public boolean markDelivered(Long id) {
        if (dataSource == null || id == null) return false;
        String now = LocalDateTime.now().toString();
        String sql = "UPDATE wpin_data SET delivery_status = '已投递', delivered_at = ?, delivered_at_unknown = 0, updated_at = ? WHERE id = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, now);
            ps.setString(2, now);
            ps.setLong(3, id);
            return ps.executeUpdate() > 0;
        } catch (Exception e) {
            log.warn("标记外聘网岗位已投递失败 (id={}): {}", id, e.getMessage());
            return false;
        }
    }

    @Override
    public Set<String> getBlackCompanies() {
        return bossService != null ? bossService.getBlackCompanies() : Set.of();
    }

    @Override
    public Set<String> getBlackJobs() {
        return bossService != null ? bossService.getBlackJobs() : Set.of();
    }

    @Override
    public Set<String> getBlackRecruiters() {
        return Set.of();
    }

    public static CanonicalJob toCanonical(WpinJobEntity e) {
        if (e == null) return null;
        String jobKey = (e.getJobKey() != null && !e.getJobKey().isBlank())
                ? e.getJobKey()
                : (e.getExternalJobId() != null ? "wpin:" + e.getExternalJobId() : "wpin:" + e.getId());
        String loc = (e.getLocation() != null && !e.getLocation().isBlank())
                ? e.getLocation().trim()
                : (e.getCountryRegion() != null ? e.getCountryRegion().trim() : "");

        // 合并签证/福利/防坑标签到 jobLabels 供卡片和抽屉统一展示
        LinkedHashSet<String> labels = new LinkedHashSet<>();
        if (e.getCountryRegion() != null && !e.getCountryRegion().isBlank()) {
            labels.add("驻外:" + e.getCountryRegion().trim());
        }
        if (e.getVisaSupport() != null && !e.getVisaSupport().isBlank()) {
            labels.add(e.getVisaSupport().trim());
        }
        labels.addAll(WpinService.parseStringList(e.getWelfareTagsJson()));
        labels.addAll(WpinService.parseStringList(e.getJobLabels()));
        for (String risk : WpinService.parseStringList(e.getRiskFlagsJson())) {
            if (risk != null && !risk.isBlank()) labels.add(risk.trim());
        }

        return CanonicalJob.builder()
                .platform(ScoringModels.PLATFORM_WPIN)
                .id(e.getId())
                .jobKey(jobKey)
                .companyName(e.getCompanyName())
                .jobName(e.getJobName())
                .salary(e.getSalary())
                .location(loc)
                .experience(e.getExperience())
                .degree(e.getDegree())
                .jobDescription(e.getJobDescription())
                .jobLabels(labels.isEmpty() ? null : WpinService.writeJson(new ArrayList<>(labels)))
                .jobUrl(e.getSourceUrl())
                .companyAddress(e.getCompanyAddress())
                .industry(e.getIndustry())
                .companyScale(e.getCompanyScale())
                .recruitmentStatus(e.getRecruitmentStatus())
                .deliveryStatus(e.getDeliveryStatus() != null && !e.getDeliveryStatus().isBlank() ? e.getDeliveryStatus() : "未投递")
                .firstSeenAt(e.getFirstSeenAt() != null ? e.getFirstSeenAt() : e.getCreatedAt())
                .lastSeenAt(e.getLastSeenAt())
                .seenCount(e.getSeenCount())
                .observationStatus(e.getObservationStatus())
                .userIgnored(e.getUserIgnored())
                .userArchived(e.getUserArchived())
                .isBaseline(e.getIsBaseline())
                .closedAt(e.getClosedAt())
                .searchKeywords(e.getSearchKeywords())
                .trackIdsJson(e.getTrackIdsJson())
                .sourceType(CanonicalJob.normalizeSourceType(e.getSourceType()))
                .createdAt(e.getCreatedAt())
                .updatedAt(e.getUpdatedAt())
                .build();
    }
}
