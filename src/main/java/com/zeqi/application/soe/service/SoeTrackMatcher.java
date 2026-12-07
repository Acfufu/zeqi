package com.zeqi.application.soe.service;

import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.dto.ScoringModels.PreferenceProfileDto;
import com.zeqi.application.scoring.entity.JobTrackEntity;
import com.zeqi.application.scoring.service.JobTrackService;
import com.zeqi.application.scoring.service.PreferenceProfileService;
import com.zeqi.application.soe.collector.SoeCollector.CollectedSoeItem;
import com.zeqi.application.soe.dto.SoeModels.SoeConfigDto;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * 央国企岗位“宽进严选”本地归轨器。
 * <p>
 * 规则：
 * 1. 常规采集宽进，单方向拉取仅纳入匹配该方向的岗位。
 * 2. 若岗位的关键词与城市符合启用方向，且未命中排除词，则将其 trackId 写入 track_ids_json，
 *    同时自动在主轨道与命中轨道上计算 0-Token 简历匹配分。
 */
@Component
public class SoeTrackMatcher {

    record Scope(List<JobTrackEntity> tracks, Map<Long, PreferenceProfileDto> profiles,
                 List<String> inheritedCities, List<String> keywords) {
        List<String> cities(SoeConfigDto config, Long explicitTrackId) {
            if (explicitTrackId != null && !inheritedCities.isEmpty()) return inheritedCities;
            if (config != null && config.getTargetCities() != null && !config.getTargetCities().isEmpty()) {
                return config.getTargetCities();
            }
            return inheritedCities;
        }
    }

    static List<JobTrackEntity> activeTracks(JobTrackService service) {
        if (service == null) return List.of();
        List<JobTrackEntity> available = service.listTrackEntities().stream()
                .filter(t -> t != null && t.getId() != null && !JobTrackService.isBaselineOnly(t))
                .toList();
        List<JobTrackEntity> bound = available.stream().filter(t ->
                JobTrackService.resolveStoredPlatforms(t.getPlatformsJson()).contains(ScoringModels.PLATFORM_SOE))
                .toList();
        return (bound.isEmpty() && service.isSoeUsingDefaultInheritedTracks() ? available : bound).stream()
                .filter(t -> Integer.valueOf(1).equals(t.getEnabled())).toList();
    }

    static List<JobTrackEntity> selectTracks(List<JobTrackEntity> tracks, Long trackId) {
        if (trackId == null) return tracks;
        return List.of(tracks.stream().filter(t -> trackId.equals(t.getId())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("求职方向已停用、删除或未绑定央国企，请重新选择")));
    }

    static Scope resolveScope(JobTrackService service, PreferenceProfileService preferences, Long trackId) {
        List<JobTrackEntity> tracks = selectTracks(activeTracks(service), trackId);
        Map<Long, PreferenceProfileDto> profiles = new LinkedHashMap<>();
        Set<String> cities = new LinkedHashSet<>();
        Set<String> keywords = new LinkedHashSet<>();
        for (JobTrackEntity track : tracks) {
            PreferenceProfileDto profile = service.getProfileForTrack(track.getId());
            if (profile != null) {
                profiles.put(track.getId(), profile);
                addCity(cities, profile);
            }
            keywords.addAll(JobTrackService.resolveTrackKeywords(track, profile));
        }
        if (trackId == null && cities.isEmpty() && preferences != null) {
            addCity(cities, preferences.getOrCreateActiveProfile());
        }
        return new Scope(tracks, profiles, List.copyOf(cities), List.copyOf(keywords));
    }

    private static void addCity(Set<String> cities, PreferenceProfileDto profile) {
        if (profile != null && profile.getHomeCity() != null && !profile.getHomeCity().isBlank()) {
            cities.add(profile.getHomeCity().trim());
        }
    }

    public List<Long> matchTrackIds(
            CollectedSoeItem item,
            List<JobTrackEntity> soeBoundTracks,
            Map<Long, ScoringModels.PreferenceProfileDto> profilesByTrackId,
            Long explicitTrackId
    ) {
        LinkedHashSet<Long> matched = new LinkedHashSet<>();
        if (item == null || soeBoundTracks == null || soeBoundTracks.isEmpty()) {
            return List.of();
        }
        String haystack = ((item.getJobName() != null ? item.getJobName() : "") + " "
                + (item.getJobDescription() != null ? item.getJobDescription() : "") + " "
                + (item.getMajorRequirements() != null ? item.getMajorRequirements() : "") + " "
                + (item.getIndustry() != null ? item.getIndustry() : "")).toLowerCase(Locale.ROOT);
        String loc = item.getLocation() != null ? item.getLocation() : "";

        for (JobTrackEntity track : soeBoundTracks) {
            if (track == null || track.getId() == null || !Integer.valueOf(1).equals(track.getEnabled())) continue;
            if (explicitTrackId != null && !explicitTrackId.equals(track.getId())) continue;
            ScoringModels.PreferenceProfileDto profile = profilesByTrackId != null ? profilesByTrackId.get(track.getId()) : null;
            List<String> kws = JobTrackService.resolveTrackKeywords(track, profile);
            List<String> excluded = profile != null ? profile.getExcludeKeywords() : null;
            if ((excluded == null || !matchesAnyKeyword(haystack, excluded))
                    && (kws.isEmpty() || matchesAnyKeyword(haystack, kws)) && cityCompatible(loc, profile)) {
                matched.add(track.getId());
            }
        }
        return new ArrayList<>(matched);
    }

    private static boolean matchesAnyKeyword(String haystackLower, List<String> keywords) {
        for (String kw : keywords) {
            if (kw == null || kw.isBlank()) continue;
            String k = kw.trim().toLowerCase(Locale.ROOT);
            if (haystackLower.contains(k)) return true;
            // 支持常见带空格或斜杠的复合词分段命中（如 "Java 后端"）
            String[] tokens = k.split("[\\s/、,，-]+");
            if (tokens.length > 1) {
                for (String t : tokens) {
                    if (t.length() >= 2 && haystackLower.contains(t)) return true;
                }
            }
        }
        return false;
    }

    private static boolean cityCompatible(String jobLocation, ScoringModels.PreferenceProfileDto profile) {
        if (profile == null || profile.getHomeCity() == null || profile.getHomeCity().isBlank()) return true;
        if (jobLocation == null || jobLocation.isBlank() || jobLocation.contains("全国") || jobLocation.equals("中国")) return true;
        if (SoeCityCodes.isNationwide(profile.getHomeCity())) return true;
        String city = SoeCityCodes.resolve(profile.getHomeCity()).map(SoeCityCodes.CityCode::cityName)
                .orElseGet(() -> profile.getHomeCity().trim().replaceAll("市$", ""));
        if (jobLocation.contains(city)) return true;
        String location = jobLocation.trim().replaceFirst("(?:壮族自治区|回族自治区|维吾尔自治区|自治区|省)$", "");
        return SoeCityCodes.resolveProvinceName(profile.getHomeCity()).filter(location::equals).isPresent();
    }
}
