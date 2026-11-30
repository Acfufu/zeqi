package com.zeqi.application.scoring.platform;

import com.zeqi.application.entity.BossJobDataEntity;
import com.zeqi.application.scoring.dto.ScoringModels;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * 招聘平台适配器注册中心。
 */
@Component
public class PlatformJobAdapterRegistry {

    private final Map<String, PlatformJobAdapter> adapters = new LinkedHashMap<>();

    @Autowired
    public PlatformJobAdapterRegistry(List<PlatformJobAdapter> adapterList) {
        if (adapterList != null) {
            for (PlatformJobAdapter adapter : adapterList) {
                if (adapter != null && adapter.platform() != null) {
                    adapters.put(ScoringModels.normalizePlatform(adapter.platform()), adapter);
                }
            }
        }
    }

    public PlatformJobAdapter getRequired(String platform) {
        String key = ScoringModels.normalizePlatform(platform);
        PlatformJobAdapter adapter = adapters.get(key);
        if (adapter == null) {
            throw new IllegalArgumentException("平台适配器未注册: " + key);
        }
        return adapter;
    }

    public Optional<PlatformJobAdapter> find(String platform) {
        if (platform == null || platform.isBlank()) {
            return Optional.ofNullable(adapters.get(ScoringModels.PLATFORM_BOSS));
        }
        try {
            return Optional.ofNullable(adapters.get(ScoringModels.normalizePlatform(platform)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    public List<PlatformCapabilities> listCapabilities() {
        List<PlatformCapabilities> result = new ArrayList<>();
        for (String p : ScoringModels.ALL_PLATFORMS) {
            PlatformJobAdapter adapter = adapters.get(p);
            if (adapter != null) {
                result.add(adapter.capabilities());
            }
        }
        return result;
    }

    public List<PlatformJobAdapter> listAllAdapters() {
        List<PlatformJobAdapter> result = new ArrayList<>();
        for (String p : ScoringModels.ALL_PLATFORMS) {
            PlatformJobAdapter adapter = adapters.get(p);
            if (adapter != null) {
                result.add(adapter);
            }
        }
        return result;
    }

    public List<BossJobDataEntity> listScoringViews(String platform) {
        List<CanonicalJob> jobs = getRequired(platform).listAllJobs();
        List<BossJobDataEntity> views = new ArrayList<>(jobs.size());
        for (CanonicalJob job : jobs) {
            views.add(job.toScoringView());
        }
        return views;
    }

    public BossJobDataEntity getScoringViewById(String platform, Long id) {
        if (id == null) return null;
        CanonicalJob job = getRequired(platform).getJobById(id);
        return job != null ? job.toScoringView() : null;
    }
}
