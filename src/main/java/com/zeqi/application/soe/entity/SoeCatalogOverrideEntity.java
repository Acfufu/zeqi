package com.zeqi.application.soe.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 央国企官方源目录在线刷新缓存实体（表 soe_catalog_override，固定 id=1）。
 */
@Data
@TableName("soe_catalog_override")
public class SoeCatalogOverrideEntity {

    @TableId(type = IdType.INPUT)
    private Long id;

    @TableField("catalog_version")
    private String catalogVersion;

    @TableField("catalog_json")
    private String catalogJson;

    @TableField("source_url")
    private String sourceUrl;

    @TableField("refreshed_at")
    private LocalDateTime refreshedAt;
}
