package com.zeqi.worker.job51;

import lombok.Data;
import lombok.SneakyThrows;

import java.util.List;

/**
 * 51job（前程无忧）采集与投递配置（与 job51_config 专表字段对齐）。
 */
@Data
public class Job51Config {
    public static final int DEFAULT_MONITOR_INTERVAL_MINUTES = 30;
    public static final String DEFAULT_MONITOR_ACTIVE_HOURS = "09:00-21:00";
    public static final int DEFAULT_MONITOR_MAX_SCAN = 40;
    public static final int DEFAULT_MONITOR_DETAIL_CLICK_LIMIT = 15;
    public static final int DEFAULT_MONITOR_DAILY_DETAIL_LIMIT = 150;
    public static final int DEFAULT_MONITOR_DETAIL_COOLDOWN_HOURS = 24;
    public static final int DEFAULT_DAILY_DELIVER_LIMIT = 30;

    /** 搜索关键词列表 */
    private List<String> keywords;

    /** 城市编码列表 */
    private List<String> jobArea;

    /** 薪资范围编码列表 */
    private List<String> salary;

    /** 是否启用自动投递（默认 false：安全纯采集模式） */
    private Boolean autoDeliver = Boolean.FALSE;

    /** 是否启用定时增量监控 */
    private Boolean monitorEnabled = Boolean.FALSE;

    /** 定时监控间隔（分钟） */
    private Integer monitorIntervalMinutes = DEFAULT_MONITOR_INTERVAL_MINUTES;

    /** 允许监控时段（HH:mm-HH:mm） */
    private String monitorActiveHours = DEFAULT_MONITOR_ACTIVE_HOURS;

    /** 增量快扫每关键词最大扫描岗位数 */
    private Integer monitorMaxScan = DEFAULT_MONITOR_MAX_SCAN;

    /** 单轮详情抓取上限 */
    private Integer monitorDetailClickLimit = DEFAULT_MONITOR_DETAIL_CLICK_LIMIT;

    /** 每日详情抓取上限 */
    private Integer monitorDailyDetailLimit = DEFAULT_MONITOR_DAILY_DETAIL_LIMIT;

    /** 详情复查冷却时长（小时） */
    private Integer monitorDetailCooldownHours = DEFAULT_MONITOR_DETAIL_COOLDOWN_HOURS;

    /** 冷却抽检老岗评级 */
    private List<String> monitorRescanGrades = List.of("S", "A");

    /** 每日自动投递安全上限 */
    private Integer dailyDeliverLimit = DEFAULT_DAILY_DELIVER_LIMIT;

    @SneakyThrows
    public static Job51Config init() {
        throw new UnsupportedOperationException("请在 Job51JobService 中通过 ConfigService 构建配置");
    }
}
