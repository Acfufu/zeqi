package com.zeqi.application.scoring.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * M4（Issue #2A）：沟通跟进回复草稿本地实体（纯个人业务表，不入模板库白名单）。
 */
@Data
@TableName("comm_reply_draft")
public class CommReplyDraftEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("snapshot_id")
    private Long snapshotId;

    @TableField("platform")
    private String platform;

    @TableField("external_thread_key")
    private String externalThreadKey;

    @TableField("context_paste")
    private String contextPaste;

    @TableField("draft_text")
    private String draftText;

    @TableField("strategy_notes")
    private String strategyNotes;

    @TableField("risk_tags_json")
    private String riskTagsJson;

    @TableField("is_risky")
    private Integer isRisky;

    @TableField("model_used")
    private String modelUsed;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
