package com.zeqi.application.scoring.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 公司客观背调缓存实体（Phase 3 启用，Phase 1A 先行建表保证 schema 稳定）
 */
@Data
@TableName("company_research_cache")
public class CompanyResearchCacheEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("company_name")
    private String companyName;

    @TableField("research_key")
    private String researchKey;

    @TableField("legal_entity_name")
    private String legalEntityName;

    @TableField("industry")
    private String industry;

    @TableField("city_hint")
    private String cityHint;

    @TableField("cache_version")
    private Integer cacheVersion;

    @TableField("snapshot_json")
    private String snapshotJson;

    @TableField("evidences_json")
    private String evidencesJson;

    @TableField("red_flags_json")
    private String redFlagsJson;

    @TableField("user_notes")
    private String userNotes;

    @TableField("user_notes_updated_at")
    private LocalDateTime userNotesUpdatedAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;

    @TableField("expires_at")
    private LocalDateTime expiresAt;
}
