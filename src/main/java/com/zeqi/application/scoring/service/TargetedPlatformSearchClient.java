package com.zeqi.application.scoring.service;

import com.zeqi.application.scoring.dto.ExploreSearchModels.ExploreJobItemDto;
import com.zeqi.application.scoring.dto.ExploreSearchModels.PlatformReadinessDto;

import java.util.List;

/**
 * T-44：跨平台只读定向搜索客户端抽象（80/20 解耦：scoring 层不直接依赖 Playwright 细节，便于单测注入桩实现）。
 */
public interface TargetedPlatformSearchClient {

    record LivePlatformSearchResult(
            String platform,
            String status,
            String message,
            long elapsedMs,
            List<ExploreJobItemDto> items
    ) {}

    /**
     * 查询各平台当前登录态、风控冷却与实时搜索就绪状态。
     */
    List<PlatformReadinessDto> listPlatformReadiness();

    /**
     * 对指定单个平台执行只读首页搜索（仅抓第 1 页卡片，严禁点详情页、严禁发消息或投递）。
     */
    LivePlatformSearchResult searchPlatformFirstPage(String platform, String query, String city, int maxItems);
}
