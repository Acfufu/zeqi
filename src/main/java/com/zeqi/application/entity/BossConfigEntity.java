package com.zeqi.application.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("boss_config")
public class BossConfigEntity {
    @TableId(type = IdType.AUTO)
    /** 主键ID */
    private Long id;
    /** 调试模式（1=开启，0=关闭） */
    private Integer debugger;
    /** 页面操作等待时间（秒） */
    private Integer waitTime;
    /** 搜索关键词（逗号或括号列表，例如 "[Java,后端]" 或 "Java,后端"） */
    private String keywords;
    /** 城市（名称或代码，支持列表） */
    private String cityCode;
    /** 行业（名称或代码，支持列表） */
    private String industry;
    /** 职位类型（名称或代码，单值或列表，优先取第一项） */
    private String jobType;
    /** 工作经验（名称或代码，支持列表） */
    private String experience;
    /** 学历要求（名称或代码，支持列表） */
    private String degree;
    /** 薪资区间（名称或代码，支持列表） */
    private String salary;
    /** 公司规模（名称或代码，支持列表） */
    private String scale;
    /** 融资阶段（名称或代码，支持列表） */
    private String stage;
    /** 默认打招呼语（当AI返回为空时使用） */
    private String sayHi;
    /** 期望薪资下限（单位：元/日或元/月，按平台规则解析） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer expectedSalaryMin;
    /** 期望薪资上限（单位：元/日或元/月，按平台规则解析） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer expectedSalaryMax;
    /** 是否启用AI生成打招呼（1=启用，0=关闭） */
    private Integer enableAi;
    /** 是否发送图片简历（1=启用，0=关闭） */
    private Integer sendImgResume;
    /** 关联的简历中心默认版本 ID（NULL 时回退全局活跃简历或历史单图） */
    private Long defaultResumeId;
    /** 是否向已沟通Boss再次发送消息（1=启用，0=关闭） */
    private Integer allowRepeatChat;
    /** 重复沟通消息，每行一条。 */
    private String repeatChatMessages;
    /** 是否过滤不在线HR（1=启用，0=关闭） */
    private Integer filterDeadHr;
    /** HR不在线状态列表（逗号或括号列表） */
    private String deadStatus;
    /** 是否启用自动打招呼（1=开启，0=关闭；默认关闭，避免监控时误投） */
    private Integer autoGreet;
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
    /** 监控模式单轮详情点击上限（默认15） */
    private Integer monitorDetailClickLimit;
    /** 深度建库模式单轮详情点击上限（默认60） */
    private Integer fullDetailClickLimit;
    /** 深度建库模式是否强制重刷已有完整详情的老岗（1=开启，0=默认关闭仅抓新岗与缺详情岗） */
    private Integer fullRefreshExisting;
    /** 监控模式每日详情点击上限（默认150，全模式共享） */
    private Integer monitorDailyDetailLimit;
    /** 监控模式高优老岗详情复查冷却时长（小时，默认24） */
    private Integer monitorDetailCooldownHours;
    /** 监控模式冷却抽检老岗评级（逗号分隔如 "S,A"，"NONE" 表示关闭周期抽检） */
    private String monitorRescanGrades;
    /** 监控/增量快扫是否优先尝试切换「最新」排序（1=开启，0=关闭） */
    private Integer monitorPreferLatestSort;
    /** 每日自动打招呼上限（默认30） */
    private Integer dailyGreetLimit;
    /** 单次手动勾选批量打招呼上限（范围 1-30，默认 10） */
    private Integer manualBatchDeliverLimit;
    /** 是否启用平台自选求职期望推荐流采集（1=开启，0=关闭；首次探测到自选期望自动开启） */
    private Integer enableExpectFeed;
    /** 是否启用关键词搜索采集（1=开启，0=关闭；默认开启，作为辅助或独立通道） */
    private Integer enableKeywordSearch;
    /** 岗位池水位闸暂停上限（0=关闭，开启范围 20-500，默认 120） */
    private Integer pendingQueueLimit;
    /** 岗位池水位闸恢复水位（滞回下限，默认 90） */
    private Integer pendingQueueResumeLimit;
    /** 创建时间 */
    private LocalDateTime createdAt;
    /** 更新时间 */
    private LocalDateTime updatedAt;
}
