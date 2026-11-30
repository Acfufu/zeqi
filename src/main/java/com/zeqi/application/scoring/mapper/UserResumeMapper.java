package com.zeqi.application.scoring.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.zeqi.application.scoring.entity.UserResumeEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 本地简历档案表 Mapper
 */
@Mapper
public interface UserResumeMapper extends BaseMapper<UserResumeEntity> {
    @Insert("""
            INSERT OR IGNORE INTO resume_tailor_dismissal (platform, job_id, target_track_id)
            VALUES (#{platform}, #{jobId}, #{trackId,jdbcType=BIGINT})
            """)
    void dismissTailor(@Param("platform") String platform, @Param("jobId") Long jobId, @Param("trackId") Long trackId);

    @Select("""
            SELECT EXISTS (SELECT 1 FROM resume_tailor_dismissal
                WHERE platform = #{platform} AND job_id = #{jobId} AND target_track_id IS #{trackId,jdbcType=BIGINT})
            """)
    boolean isTailorDismissed(@Param("platform") String platform, @Param("jobId") Long jobId, @Param("trackId") Long trackId);
}
