package com.zeqi.application.scoring.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.platform.PlatformCapabilities;
import com.zeqi.application.scoring.platform.PlatformJobAdapterRegistry;
import com.zeqi.application.service.ConfigService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * M5：拓展/海外平台按需显隐配置服务。
 * 持久化于 config 表键 ENABLED_OPTIONAL_PLATFORMS_JSON（默认空数组 []），
 * 确保未开启的海外平台不在默认侧栏和总览告警中打扰普通国内求职者。
 */
@Slf4j
@Service
public class OptionalPlatformVisibilityService {

    public static final String CONFIG_KEY_ENABLED_OPTIONAL_PLATFORMS = "ENABLED_OPTIONAL_PLATFORMS_JSON";
    public static final Set<String> OPTIONAL_PLATFORM_CATALOG = Set.of(ScoringModels.PLATFORM_WPIN);

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final ConfigService configService;
    private final PlatformJobAdapterRegistry adapterRegistry;
    private volatile List<String> inMemoryFallback = List.of();

    @Autowired
    public OptionalPlatformVisibilityService(
            @Autowired(required = false) ConfigService configService,
            @Autowired(required = false) PlatformJobAdapterRegistry adapterRegistry
    ) {
        this.configService = configService;
        this.adapterRegistry = adapterRegistry;
    }

    public List<String> getEnabledOptionalPlatforms() {
        String raw = configService != null
                ? configService.getConfigValue(CONFIG_KEY_ENABLED_OPTIONAL_PLATFORMS)
                : null;
        if (raw == null) {
            return inMemoryFallback;
        }
        return parseEnabledList(raw);
    }

    public boolean isOptionalPlatformEnabled(String rawPlatform) {
        if (rawPlatform == null || rawPlatform.isBlank()) return false;
        try {
            String norm = ScoringModels.normalizePlatform(rawPlatform);
            return getEnabledOptionalPlatforms().contains(norm);
        } catch (Exception e) {
            return false;
        }
    }

    public List<String> setEnabledOptionalPlatforms(List<String> requested) {
        LinkedHashSet<String> valid = new LinkedHashSet<>();
        if (requested != null) {
            for (String item : requested) {
                if (item == null || item.isBlank()) continue;
                try {
                    String norm = ScoringModels.normalizePlatform(item);
                    if (isOptionalPlatform(norm)) {
                        valid.add(norm);
                    }
                } catch (Exception ignored) {}
            }
        }
        List<String> list = new ArrayList<>(valid);
        String json = writeJson(list);
        if (configService != null) {
            configService.updateConfig(CONFIG_KEY_ENABLED_OPTIONAL_PLATFORMS, json);
        } else {
            inMemoryFallback = List.copyOf(list);
        }
        return list;
    }

    public List<String> toggleOptionalPlatform(String rawPlatform, boolean enabled) {
        String norm = ScoringModels.normalizePlatform(rawPlatform);
        if (!isOptionalPlatform(norm)) {
            throw new IllegalArgumentException("该平台不支持作为拓展平台切换显隐：" + norm);
        }
        LinkedHashSet<String> current = new LinkedHashSet<>(getEnabledOptionalPlatforms());
        if (enabled) current.add(norm);
        else current.remove(norm);
        return setEnabledOptionalPlatforms(new ArrayList<>(current));
    }

    public List<Map<String, Object>> listOptionalPlatformDescriptors() {
        List<String> enabled = getEnabledOptionalPlatforms();
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        if (adapterRegistry != null) {
            for (PlatformCapabilities cap : adapterRegistry.listCapabilities()) {
                if (cap != null && cap.isOptInByDefault()) {
                    seen.add(cap.getPlatform());
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("platform", cap.getPlatform());
                    item.put("displayName", cap.getDisplayName());
                    item.put("shortLabel", cap.getShortLabel());
                    item.put("overseas", cap.isOverseas());
                    item.put("optInByDefault", true);
                    item.put("enabled", enabled.contains(cap.getPlatform()));
                    out.add(item);
                }
            }
        }
        for (String p : OPTIONAL_PLATFORM_CATALOG) {
            if (!seen.contains(p)) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("platform", p);
                item.put("displayName", ScoringModels.platformLabel(p));
                item.put("shortLabel", ScoringModels.platformShortLabel(p));
                item.put("overseas", true);
                item.put("optInByDefault", true);
                item.put("enabled", enabled.contains(p));
                out.add(item);
            }
        }
        return out;
    }

    private boolean isOptionalPlatform(String norm) {
        if (OPTIONAL_PLATFORM_CATALOG.contains(norm)) return true;
        if (adapterRegistry != null) {
            return adapterRegistry.find(norm)
                    .map(a -> a.capabilities() != null && a.capabilities().isOptInByDefault())
                    .orElse(false);
        }
        return false;
    }

    private List<String> parseEnabledList(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        try {
            List<String> parsed = MAPPER.readValue(raw.trim(), new TypeReference<>() {});
            LinkedHashSet<String> valid = new LinkedHashSet<>();
            for (String item : parsed) {
                if (item == null || item.isBlank()) continue;
                try {
                    String norm = ScoringModels.normalizePlatform(item);
                    if (isOptionalPlatform(norm)) valid.add(norm);
                } catch (Exception ignored) {}
            }
            return new ArrayList<>(valid);
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String writeJson(List<String> list) {
        try {
            return MAPPER.writeValueAsString(list != null ? list : List.of());
        } catch (Exception e) {
            return "[]";
        }
    }
}
