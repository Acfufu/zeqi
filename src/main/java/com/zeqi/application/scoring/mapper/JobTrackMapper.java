package com.zeqi.application.scoring.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.zeqi.application.scoring.entity.JobTrackEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 「求职岗位（Job Track）」主表 Mapper
 */
@Mapper
public interface JobTrackMapper extends BaseMapper<JobTrackEntity> {
}
