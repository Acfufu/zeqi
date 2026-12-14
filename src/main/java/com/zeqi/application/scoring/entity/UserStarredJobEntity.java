package com.zeqi.application.scoring.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * T-46：全站跨平台星标关注岗位实体（个人业务表，绝不入 BuildCleanTemplateDb 白名单）。
 */
@Data
@TableName("user_starred_job")
public class UserStarredJobEntity {

    public static final String ORIGIN_PLATFORM_LIST = "PLATFORM_LIST";
    public static final String ORIGIN_TARGETED_SEARCH = "TARGETED_SEARCH";
    public static final String ORIGIN_PLATFORM_FAVORITE = "PLATFORM_FAVORITE";
    public static final String ORIGIN_DISMISSED = "DISMISSED";

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("platform")
    private String platform;

    @TableField("job_key")
    private String jobKey;

    @TableField("source_row_id")
    private Long sourceRowId;

    @TableField("company_name")
    private String companyName;

    @TableField("job_name")
    private String jobName;

    @TableField("salary")
    private String salary;

    @TableField("location")
    private String location;

    @TableField("job_url")
    private String jobUrl;

    @TableField("track_id")
    private Long trackId;

    @TableField("origin_type")
    private String originType;

    @TableField("note")
    private String note;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
