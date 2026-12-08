package com.zeqi.worker.zhilian;

import lombok.Data;
import lombok.SneakyThrows;

import java.util.List;

/**
 * 智联招聘采集与投递配置（与 zhilian_config 专表字段对齐）。
 */
@Data
public class ZhilianConfig {
    public static final int DEFAULT_MONITOR_INTERVAL_MINUTES = com.zeqi.worker.utils.CollectionLimitPolicy.DEFAULT_MONITOR_INTERVAL_MINUTES;
    public static final String DEFAULT_MONITOR_ACTIVE_HOURS = "09:00-21:00";
    public static final int DEFAULT_MONITOR_MAX_SCAN = com.zeqi.worker.utils.CollectionLimitPolicy.DEFAULT_MONITOR_MAX_SCAN;
    public static final int DEFAULT_FULL_MAX_SCAN = com.zeqi.worker.utils.CollectionLimitPolicy.DEFAULT_FULL_MAX_SCAN;
    public static final int DEFAULT_MONITOR_DETAIL_CLICK_LIMIT = com.zeqi.worker.utils.CollectionLimitPolicy.DEFAULT_MONITOR_DETAIL_CLICK_LIMIT;
    public static final int DEFAULT_FULL_DETAIL_CLICK_LIMIT = com.zeqi.worker.utils.CollectionLimitPolicy.DEFAULT_FULL_DETAIL_CLICK_LIMIT;
    public static final int DEFAULT_MONITOR_DAILY_DETAIL_LIMIT = com.zeqi.worker.utils.CollectionLimitPolicy.DEFAULT_DAILY_DETAIL_LIMIT;
    public static final int DEFAULT_MONITOR_DETAIL_COOLDOWN_HOURS = com.zeqi.worker.utils.CollectionLimitPolicy.DEFAULT_DETAIL_COOLDOWN_HOURS;
    public static final boolean DEFAULT_FULL_REFRESH_EXISTING = com.zeqi.worker.utils.CollectionLimitPolicy.DEFAULT_FULL_REFRESH_EXISTING;
    public static final int DEFAULT_DAILY_DELIVER_LIMIT = com.zeqi.worker.utils.CollectionLimitPolicy.DEFAULT_DAILY_DELIVER_LIMIT;

    /** 搜索关键词列表 */
    private List<String> keywords;

    /** 城市编码（"0" 表示全国/不限） */
    private String cityCode;

    /** 薪资范围（"0" 表示不限） */
    private String salary;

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

    /** 深度建库每关键词最大扫描岗位数 */
    private Integer fullMaxScan = DEFAULT_FULL_MAX_SCAN;

    /** 增量快扫单轮详情抓取上限 */
    private Integer monitorDetailClickLimit = DEFAULT_MONITOR_DETAIL_CLICK_LIMIT;

    /** 深度建库单轮详情抓取上限 */
    private Integer fullDetailClickLimit = DEFAULT_FULL_DETAIL_CLICK_LIMIT;

    /** 深度建库模式是否强制重刷已有完整详情的老岗 */
    /** 保留字段，用于兼容配置结构。只有 Boss 支持强制重刷，本平台仅补抓缺少 JD 的岗位。 */
    private Boolean fullRefreshExisting = DEFAULT_FULL_REFRESH_EXISTING;

    /** 全模式共享每日详情抓取上限 */
    private Integer monitorDailyDetailLimit = DEFAULT_MONITOR_DAILY_DETAIL_LIMIT;

    /** 详情复查冷却时长（小时） */
    private Integer monitorDetailCooldownHours = DEFAULT_MONITOR_DETAIL_COOLDOWN_HOURS;

    /** 冷却抽检老岗评级 */
    private List<String> monitorRescanGrades = List.of("S", "A");

    /** 每日自动投递上限 */
    private Integer dailyDeliverLimit = DEFAULT_DAILY_DELIVER_LIMIT;

    /** 是否启用平台自选求职期望推荐流 */
    private Boolean enableExpectFeed = Boolean.FALSE;

    /** 是否启用关键词搜索采集 */
    private Boolean enableKeywordSearch = Boolean.TRUE;

    /** 岗位池水位闸暂停上限（0=关闭，默认 120） */
    private Integer pendingQueueLimit = com.zeqi.worker.utils.CollectionLimitPolicy.DEFAULT_PENDING_QUEUE_LIMIT;

    /** 岗位池水位闸恢复水位（默认 90） */
    private Integer pendingQueueResumeLimit = com.zeqi.worker.utils.CollectionLimitPolicy.DEFAULT_PENDING_QUEUE_RESUME_LIMIT;

    @SneakyThrows
    public static ZhilianConfig init() {
        throw new UnsupportedOperationException("请在 ZhilianJobService 中通过 ConfigService 构建配置");
    }
}
