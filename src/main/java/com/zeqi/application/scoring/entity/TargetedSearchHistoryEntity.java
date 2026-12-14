package com.zeqi.application.scoring.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * T-44：探索寻岗最近 10 条搜索历史实体（个人业务表，绝不入 BuildCleanTemplateDb 白名单）。
 */
@Data
@TableName("targeted_search_history")
public class TargetedSearchHistoryEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("company_query")
    private String companyQuery;

    @TableField("role_query")
    private String roleQuery;

    @TableField("city_query")
    private String cityQuery;

    @TableField("track_id")
    private Long trackId;

    @TableField("selected_platforms_json")
    private String selectedPlatformsJson;

    @TableField("local_hit_count")
    private Integer localHitCount;

    @TableField("live_hit_count")
    private Integer liveHitCount;

    @TableField("last_searched_at")
    private LocalDateTime lastSearchedAt;

    @TableField("created_at")
    private LocalDateTime createdAt;
}
