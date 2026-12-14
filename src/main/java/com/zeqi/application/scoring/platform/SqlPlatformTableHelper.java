package com.zeqi.application.scoring.platform;

import com.zeqi.application.service.BossService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * 智联 / 猎聘 / 51job 共享的 SQLite 观测状态、地理回填与投递状态更新工具。
 * <p>
 * 严格遵循与 Boss 一致的语义红线：
 * 1. 更新观测状态/地理坐标时绝不修改 update_time 与 delivery_status；
 * 2. 平台已确认关闭的岗位不会因「忽略 -> 恢复」而复活为 ACTIVE。
 */
@Slf4j
final class SqlPlatformTableHelper {

    private static final DateTimeFormatter SPACE_DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private SqlPlatformTableHelper() {}

    static boolean updateObservationStatus(DataSource dataSource, String table, String pkCol, Long id, String status) {
        if (dataSource == null || id == null || status == null) return false;
        if (!BossService.OBS_ACTIVE.equals(status)
                && !BossService.OBS_UNSEEN_RECENTLY.equals(status)
                && !BossService.OBS_CLOSED_CONFIRMED.equals(status)
                && !BossService.OBS_IGNORED.equals(status)) {
            return false;
        }
        try (Connection conn = dataSource.getConnection()) {
            String curObs;
            String curRecruit;
            try (PreparedStatement q = conn.prepareStatement(
                    "SELECT observation_status, recruitment_status FROM " + table + " WHERE " + pkCol + " = ?")) {
                q.setLong(1, id);
                try (ResultSet rs = q.executeQuery()) {
                    if (!rs.next()) return false;
                    curObs = rs.getString(1);
                    curRecruit = rs.getString(2);
                }
            }
            boolean platformClosed = BossService.OBS_CLOSED_CONFIRMED.equals(curObs)
                    || BossService.isClosedRecruitmentStatus(curRecruit);

            if (BossService.OBS_IGNORED.equals(status)) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE " + table + " SET user_ignored = 1 WHERE " + pkCol + " = ?")) {
                    ps.setLong(1, id);
                    return ps.executeUpdate() > 0;
                }
            }
            if (BossService.OBS_ACTIVE.equals(status)) {
                String nextObs = platformClosed ? BossService.OBS_CLOSED_CONFIRMED : BossService.OBS_ACTIVE;
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE " + table + " SET user_ignored = 0, user_archived = 0, observation_status = ? WHERE " + pkCol + " = ?")) {
                    ps.setString(1, nextObs);
                    ps.setLong(2, id);
                    return ps.executeUpdate() > 0;
                }
            }
            if (BossService.OBS_CLOSED_CONFIRMED.equals(status)) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE " + table + " SET user_archived = 1 WHERE " + pkCol + " = ?")) {
                    ps.setLong(1, id);
                    return ps.executeUpdate() > 0;
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE " + table + " SET observation_status = ? WHERE " + pkCol + " = ?")) {
                ps.setString(1, status);
                ps.setLong(2, id);
                return ps.executeUpdate() > 0;
            }
        } catch (Exception e) {
            log.warn("更新 {} 观测状态失败 ({}={}, status={}): {}", table, pkCol, id, status, e.getMessage());
            return false;
        }
    }

    static int refreshObservationStaleness(DataSource dataSource, String table, int warnDays) {
        if (dataSource == null) return 0;
        int safeDays = Math.max(1, warnDays);
        String cutoff = LocalDateTime.now().minusDays(safeDays).toString();
        String markUnseenSql = "UPDATE " + table + " SET observation_status = '" + BossService.OBS_UNSEEN_RECENTLY + "' " +
                "WHERE COALESCE(observation_status, '" + BossService.OBS_ACTIVE + "') = '" + BossService.OBS_ACTIVE + "' " +
                "AND COALESCE(user_ignored, 0) = 0 AND COALESCE(user_archived, 0) = 0 " +
                "AND last_seen_at IS NOT NULL AND TRIM(last_seen_at) <> '' " +
                "AND last_seen_at < ?";
        String restoreActiveSql = "UPDATE " + table + " SET observation_status = '" + BossService.OBS_ACTIVE + "' " +
                "WHERE observation_status = '" + BossService.OBS_UNSEEN_RECENTLY + "' " +
                "AND COALESCE(user_ignored, 0) = 0 AND COALESCE(user_archived, 0) = 0 " +
                "AND last_seen_at IS NOT NULL AND TRIM(last_seen_at) <> '' " +
                "AND last_seen_at >= ?";
        try {
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            return jdbc.update(markUnseenSql, cutoff) + jdbc.update(restoreActiveSql, cutoff);
        } catch (Exception e) {
            log.warn("刷新 {} 观测过期状态失败: {}", table, e.getMessage());
            return 0;
        }
    }

    static boolean updateGeoFields(
            DataSource dataSource,
            String table,
            String pkCol,
            Long id,
            Double longitude,
            Double latitude,
            String businessDistrict,
            String geoSource
    ) {
        if (dataSource == null || id == null || longitude == null || latitude == null) {
            return false;
        }
        String trimmedBiz = businessDistrict != null ? businessDistrict.trim() : "";
        String src = (geoSource != null && !geoSource.isBlank()) ? geoSource.trim() : "AMAP_GEOCODE";
        String sql = "UPDATE " + table + " SET " +
                "longitude = ?, latitude = ?, " +
                "business_district = COALESCE(NULLIF(business_district, ''), NULLIF(?, '')), " +
                "geo_source = ? " +
                "WHERE " + pkCol + " = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setDouble(1, longitude);
            ps.setDouble(2, latitude);
            ps.setString(3, trimmedBiz);
            ps.setString(4, src);
            ps.setLong(5, id);
            return ps.executeUpdate() > 0;
        } catch (Exception e) {
            log.warn("回填 {} 地理坐标失败 ({}={}): {}", table, pkCol, id, e.getMessage());
            return false;
        }
    }

    static boolean attachTrackId(DataSource dataSource, String table, String pkCol, Long id, Long trackId) {
        if (dataSource == null || id == null || trackId == null || trackId <= 0) return false;
        try (Connection conn = dataSource.getConnection()) {
            String existing;
            try (PreparedStatement q = conn.prepareStatement("SELECT track_ids_json FROM " + table + " WHERE " + pkCol + " = ?")) {
                q.setLong(1, id);
                try (ResultSet rs = q.executeQuery()) {
                    if (!rs.next()) return false;
                    existing = rs.getString(1);
                }
            }
            String merged = com.zeqi.application.scoring.service.JobTrackService.mergeTrackIdsJson(existing, trackId);
            if (merged == null || merged.equals(existing)) {
                return true;
            }
            try (PreparedStatement ps = conn.prepareStatement("UPDATE " + table + " SET track_ids_json = ? WHERE " + pkCol + " = ?")) {
                ps.setString(1, merged);
                ps.setLong(2, id);
                return ps.executeUpdate() > 0;
            }
        } catch (Exception e) {
            log.warn("补充 {} 岗位方向归属失败 ({}={}, trackId={}): {}", table, pkCol, id, trackId, e.getMessage());
            return false;
        }
    }

    static boolean markDelivered(DataSource dataSource, String table, String pkCol, Long id, boolean hasDeliveredFlag) {
        if (dataSource == null || id == null) return false;
        String now = LocalDateTime.now().toString();
        String sql = hasDeliveredFlag
                ? "UPDATE " + table + " SET delivered = 1, delivery_status = '已投递', delivered_at = ?, delivered_at_unknown = 0, update_time = ? WHERE " + pkCol + " = ?"
                : "UPDATE " + table + " SET delivery_status = '已投递', delivered_at = ?, delivered_at_unknown = 0, update_time = ? WHERE " + pkCol + " = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, now);
            ps.setString(2, now);
            ps.setLong(3, id);
            return ps.executeUpdate() > 0;
        } catch (Exception e) {
            log.warn("更新 {} 已投递状态失败 ({}={}): {}", table, pkCol, id, e.getMessage());
            return false;
        }
    }

    static String resolveDeliveryStatus(String deliveryStatus, Integer deliveredFlag) {
        String trimmed = deliveryStatus != null ? deliveryStatus.trim() : "";
        // 兼容旧版猎聘/51job 仅写入 delivered=1 而未更新新增默认列 delivery_status='未投递' 的情况
        if (Integer.valueOf(1).equals(deliveredFlag) && (trimmed.isEmpty() || "未投递".equals(trimmed))) {
            return "已投递";
        }
        if (!trimmed.isEmpty()) {
            return trimmed;
        }
        return "未投递";
    }

    static LocalDateTime parseFlexibleDateTime(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String s = raw.trim();
        try {
            return LocalDateTime.parse(s);
        } catch (Exception ignored) {}
        try {
            if (s.length() >= 19) {
                return LocalDateTime.parse(s.substring(0, 19).replace('T', ' '), SPACE_DT);
            }
        } catch (Exception ignored) {}
        try {
            if (s.chars().allMatch(Character::isDigit) && s.length() >= 10) {
                long v = Long.parseLong(s);
                long millis = s.length() >= 13 ? v : v * 1000L;
                return LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault());
            }
        } catch (Exception ignored) {}
        return null;
    }
}
