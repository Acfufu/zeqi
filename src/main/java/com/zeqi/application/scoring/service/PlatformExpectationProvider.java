package com.zeqi.application.scoring.service;

import com.zeqi.application.scoring.dto.PlatformExpectationModels.ExpectationDetectionResult;

/**
 * 跨平台只读「自选求职期望」探测契约（T-18）。
 * <p>
 * P2-A 先行落地 Boss 直聘实现，P2-B 扩展至智联 / 猎聘 / 51job。
 * 严格只读：仅打开短生命周期临时标签页读取当前登录账号的求职期望，绝不修改平台期望或发起投递。
 */
public interface PlatformExpectationProvider {

    boolean supportsExpectationDetection(String platform);

    ExpectationDetectionResult detectExpectations(String platform);
}
