package com.zeqi.application.scoring.platform;

import java.util.List;
import java.util.Set;

/**
 * 招聘平台数据与操作适配器契约。
 * <p>
 * 所有平台（boss / zhilian / liepin / job51）通过实现此接口接入统一的
 * 评分、推荐、市场洞察、AI 深度研判、投后漏斗与地理分析引擎。
 */
public interface PlatformJobAdapter {

    /** 标准化平台标识：boss / zhilian / liepin / job51 */
    String platform();

    /** 平台能力清单（供前后端自适应渲染与逻辑降级） */
    PlatformCapabilities capabilities();

    /** 读取该平台全部岗位（标准视图） */
    List<CanonicalJob> listAllJobs();

    /** 按主键 ID 查询单条岗位 */
    CanonicalJob getJobById(Long id);

    /** 按稳定业务键 jobKey 查询单条岗位 */
    default CanonicalJob getJobByKey(String jobKey) {
        if (jobKey == null || jobKey.isBlank()) return null;
        for (CanonicalJob job : listAllJobs()) {
            if (jobKey.equals(job.getJobKey())) {
                return job;
            }
        }
        return null;
    }

    /** 更新岗位观测/忽略/手动归档状态 */
    boolean updateObservationStatus(Long id, String status);

    /** 将超过 warnDays 天未在增量扫描中命中的活跃岗位标记为 UNSEEN_RECENTLY */
    int refreshObservationStaleness(int warnDays);

    /** 回填或更新单条岗位的地理坐标与商圈 */
    boolean updateGeoFields(Long id, Double longitude, Double latitude, String businessDistrict, String geoSource);

    /** 标记岗位为已投递（人工确认原链投递或站内直投成功后调用） */
    boolean markDelivered(Long id);

    /** 共享黑名单（默认复用全局黑名单表） */
    default Set<String> getBlackCompanies() {
        return Set.of();
    }

    default Set<String> getBlackJobs() {
        return Set.of();
    }

    default Set<String> getBlackRecruiters() {
        return Set.of();
    }
}
