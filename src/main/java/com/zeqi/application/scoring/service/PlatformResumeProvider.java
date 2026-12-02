package com.zeqi.application.scoring.service;

import com.zeqi.application.scoring.dto.PlatformResumeModels.PlatformResumeFetchResult;

/**
 * 平台无关的「在线简历只读同步」SPI 接口。
 * Boss 直聘作为首个实现，后续智联 / 猎聘 / 51job 可按同一契约扩展。
 */
public interface PlatformResumeProvider {

    boolean supportsResumeSync(String platform);

    PlatformResumeFetchResult fetchOnlineResume(String platform);
}
