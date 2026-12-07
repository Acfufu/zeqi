package com.zeqi.application.scoring.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.zeqi.application.scoring.entity.UserSkillCatalogEntryEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 跨行业技能词库用户覆盖/增量表 Mapper（T-20）
 */
@Mapper
public interface UserSkillCatalogEntryMapper extends BaseMapper<UserSkillCatalogEntryEntity> {
}
