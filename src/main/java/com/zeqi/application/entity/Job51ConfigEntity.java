package com.zeqi.application.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("job51_config")
public class Job51ConfigEntity {
    @TableId(type = IdType.AUTO)
    /** 主键ID */
    private Long id;

    /** 搜索关键词（逗号或括号列表，例如 "[Java,后端]" 或 "Java,后端"） */
    private String keywords;

    /** 城市区域（中文名或代码，列表字符串） */
    private String jobArea;

    /** 薪资范围（中文名或代码，列表字符串） */
    private String salary;

    /** 是否启用自动投递（1=开启，0=关闭；默认关闭，纯采集安全模式） */
    private Integer autoDeliver;

    /** 是否启用定时增量监控（1=开启，0=关闭） */
    private Integer monitorEnabled;

    /** 定时监控刷新间隔（分钟，默认30） */
    private Integer monitorIntervalMinutes;

    /** 允许监控运行的时间段（HH:mm-HH:mm，默认 09:00-21:00） */
    private String monitorActiveHours;

    /** 监控模式每关键词最多扫描岗位数（默认40） */
    private Integer monitorMaxScan;

    /** 深度建库模式每关键词最多扫描岗位数（默认120） */
    private Integer fullMaxScan;

    /** 监控模式单轮详情抓取上限（默认15） */
    private Integer monitorDetailClickLimit;

    /** 深度建库模式单轮详情抓取上限（默认60） */
    private Integer fullDetailClickLimit;

    /** 保留字段，用于兼容配置结构。只有 Boss 支持强制重刷，本平台仅补抓缺少 JD 的岗位。 */
    private Integer fullRefreshExisting;

    /** 监控模式每日详情抓取上限（默认150，全模式共享） */
    private Integer monitorDailyDetailLimit;

    /** 详情复查冷却时长（小时，默认24） */
    private Integer monitorDetailCooldownHours;

    /** 冷却抽检老岗评级（默认 S,A） */
    private String monitorRescanGrades;

    /** 每日自动投递上限（默认30） */
    private Integer dailyDeliverLimit;

    /** 单次手动勾选批量申请上限（范围 1-30，默认 10） */
    private Integer manualBatchDeliverLimit;

    /** 是否启用平台自选求职期望推荐流采集（1=开启，0=关闭） */
    private Integer enableExpectFeed;

    /** 是否启用关键词搜索采集（1=开启，0=关闭；默认开启） */
    private Integer enableKeywordSearch;

    /** 岗位池水位闸暂停上限（0=关闭，默认 120） */
    private Integer pendingQueueLimit;

    /** 岗位池水位闸恢复水位（默认 90） */
    private Integer pendingQueueResumeLimit;

    /** 创建时间 */
    private LocalDateTime createdAt;

    /** 更新时间 */
    private LocalDateTime updatedAt;
}