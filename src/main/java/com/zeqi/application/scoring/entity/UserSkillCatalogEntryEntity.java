package com.zeqi.application.scoring.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 跨行业技能词库用户覆盖与自定义增量层实体（T-20）。
 * <p>
 * 内置基准词条位于 {@code skill-catalog-builtin.json}；本表仅保存用户新增词条、
 * JD 发现收录词条，以及对内置词条的别名编辑/停用覆盖记录。
 */
@Data
@TableName("user_skill_catalog_entry")
public class UserSkillCatalogEntryEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 词条稳定键：内置词覆盖复用 builtin:xxx，用户自建为 custom:xxx */
    @TableField("skill_key")
    private String skillKey;

    /** 标准展示名称 */
    @TableField("canonical")
    private String canonical;

    /** 所属行业大类代码（见 CrossIndustrySkillCatalog） */
    @TableField("category")
    private String category;

    /** JSON 字符串数组，存归一化小写别名列表 */
    @TableField("aliases_json")
    private String aliasesJson;

    /** 来源：BUILTIN_OVERRIDE | USER_ADDED | JD_DISCOVERED */
    @TableField("source")
    private String source;

    /** 是否启用：1=启用，0=停用 */
    @TableField("enabled")
    private Integer enabled;

    @TableField("created_at")
    private String createdAt;

    @TableField("updated_at")
    private String updatedAt;
}
