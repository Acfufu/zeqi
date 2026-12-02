package com.zeqi.application.scoring.service;

import com.zeqi.application.scoring.dto.PlatformExpectationModels.FavoriteListFetchResult;

/**
 * 跨平台只读「收藏 / 感兴趣岗位」拉取契约（T-18）。
 * <p>
 * P2-A 先行落地 Boss 直聘实现，P2-B 扩展至智联 / 猎聘 / 51job。
 */
public interface PlatformFavoriteSyncer {

    boolean supportsFavoriteSync(String platform);

    FavoriteListFetchResult fetchFavoriteList(String platform);
}
