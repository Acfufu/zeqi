package com.zeqi.application.controller;

import com.zeqi.application.entity.AiEntity;
import com.zeqi.application.entity.BossJobDataEntity;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.service.PreScreenScoringService;
import com.zeqi.application.scoring.service.PreferenceProfileService;
import com.zeqi.application.scoring.service.ResumeResolutionService;
import com.zeqi.application.service.AiService;
import com.zeqi.application.service.ConfigService;
import com.zeqi.application.service.BossService;
import com.zeqi.worker.boss.Boss;
import com.zeqi.worker.boss.BossConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AI配置控制器
 * 提供AI配置管理的REST API接口
 */
@RestController
@RequestMapping("/api/ai")
@CrossOrigin(origins = "*")
@Slf4j
public class AiConfigController {


    private static final Pattern STRING_PLACEHOLDER_PATTERN = Pattern.compile("(?<!%)%s");
    private static final Pattern MASK_TOKEN_PATTERN = Pattern.compile("\\[已脱敏[^\\]]+]");

    @Autowired
    private AiService aiService;

    @Autowired(required = false)
    private ConfigService configService;

    @Autowired(required = false)
    private BossService bossService;

    @Autowired(required = false)
    private PreferenceProfileService preferenceProfileService;

    @Autowired(required = false)
    private PreScreenScoringService preScreenScoringService;

    @Autowired(required = false)
    private ResumeResolutionService resumeResolutionService;

    /**
     * 获取AI配置
     * @return AI配置信息
     */
    @GetMapping("/config")
    public ResponseEntity<Map<String, Object>> getAiConfig() {
        Map<String, Object> response = new HashMap<>();

        try {
            AiEntity aiEntity = aiService.getAiConfig();

            response.put("success", true);
            response.put("data", aiEntity);
            response.put("message", "获取AI配置成功");

            return ResponseEntity.ok(response);

        } catch (Exception e) {
            log.error("获取AI配置失败", e);
            response.put("success", false);
            response.put("message", com.zeqi.application.util.UserFriendlyErrorTranslator.translate(e, "读取 AI 配置失败"));
            return ResponseEntity.internalServerError().body(response);
        }
    }

    /**
     * 保存或更新AI配置
     * @param requestBody 请求体包含introduce和prompt
     * @return 保存结果
     */
    @PostMapping("/config")
    public ResponseEntity<Map<String, Object>> saveAiConfig(@RequestBody Map<String, String> requestBody) {
        Map<String, Object> response = new HashMap<>();

        try {
            String introduce = requestBody.get("introduce");
            String prompt = requestBody.get("prompt");

            if (introduce == null && prompt == null) {
                response.put("success", false);
                response.put("message", "请提供需要更新的个人介绍或提示词");
                return ResponseEntity.badRequest().body(response);
            }

            AiEntity aiEntity = aiService.saveOrUpdateAiConfig(introduce, prompt);

            // 双向同步到求职偏好档案，并在简历输入变化时刷新本地规则预筛与旧 AI 报告状态
            if (introduce != null && preferenceProfileService != null) {
                try {
                    boolean changed = preferenceProfileService.syncResumeFromAiIntroduce(introduce);
                    if (changed && preScreenScoringService != null) {
                        ScoringModels.PreferenceProfileDto profile = preferenceProfileService.getOrCreateActiveProfile();
                        preScreenScoringService.rescoreAllBossJobs(profile);
                        preScreenScoringService.markAiDeepReportsStale(profile);
                    }
                } catch (Exception syncErr) {
                    log.warn("同步 ai.introduce 至求职偏好失败（不影响 AI 配置保存）: {}", syncErr.getMessage());
                }
            }

            response.put("success", true);
            response.put("data", aiEntity);
            response.put("message", "保存AI配置成功");

            log.info("保存AI配置成功，ID: {}", aiEntity.getId());
            return ResponseEntity.ok(response);

        } catch (Exception e) {
            log.error("保存AI配置失败", e);
            response.put("success", false);
            response.put("message", com.zeqi.application.util.UserFriendlyErrorTranslator.translate(e, "保存 AI 配置失败"));
            return ResponseEntity.internalServerError().body(response);
        }
    }

    /**
     * 健康检查接口
     * @return 服务状态
     */
    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> healthCheck() {
        Map<String, Object> response = new HashMap<>();
        response.put("success", true);
        response.put("service", "AiConfigController");
        response.put("status", "healthy");
        response.put("timestamp", System.currentTimeMillis());

        return ResponseEntity.ok(response);
    }

    /**
     * 自动打招呼模板预览与真实岗位试跑测试（绝不向 HR 发送任何消息）。
     * 与 Boss 实际投递共用 Boss.buildSanitizedAiGreetingPrompt 与 Boss.isAiRejectResponse，保证 100% 同源。
     */
    @PostMapping("/greeting/preview")
    public ResponseEntity<Map<String, Object>> previewGreeting(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> resp = new LinkedHashMap<>();
        try {
            AiEntity savedAi = aiService.getAiConfig();
            String rawIntroduce = strOpt(body, "introduce");
            String resolvedGreeting = null;
            Long resumeId = parseLongOpt(body != null ? body.get("resumeId") : null);
            Long jobId = parseLongOpt(body != null ? body.get("jobId") : null);
            Long trackId = parseLongOpt(body != null ? body.get("trackId") : null);
            BossJobDataEntity realJob = (jobId != null && bossService != null) ? bossService.getBossJobById(jobId) : null;
            if (resumeResolutionService != null) {
                Long resumeJobId = body != null && Boolean.TRUE.equals(body.get("usePlatformDefault")) ? null : jobId;
                var snap = resumeResolutionService.resolve(
                        new ResumeResolutionService.ResumeContext(resumeId, "boss", resumeJobId, null,
                                realJob != null ? realJob.getJobName() : null,
                                trackId != null ? String.valueOf(trackId) : null)
                );
                if (rawIntroduce == null) rawIntroduce = snap.aiBackgroundIntroduce();
                resolvedGreeting = snap.directGreetingText();
            } else if (resumeId != null) {
                throw new ResumeResolutionService.SelectedResumeMissingException();
            }
            if (rawIntroduce == null) {
                rawIntroduce = savedAi != null && savedAi.getIntroduce() != null ? savedAi.getIntroduce() : "";
            }
            String rawPrompt = strOpt(body, "prompt");
            if (rawPrompt == null) {
                rawPrompt = savedAi != null ? savedAi.getPrompt() : null;
            }

            BossConfig bossCfg = null;
            try {
                if (bossService != null) bossCfg = bossService.loadBossConfig();
            } catch (Exception ignore) {}

            String fallbackSayHi = strOpt(body, "fallbackSayHi");
            if (fallbackSayHi == null || fallbackSayHi.isBlank()) {
                String platformGreeting = firstNonBlank(bossCfg != null ? bossCfg.getSayHi() : null,
                        "您好，看到贵司在招这个岗位非常契合我的过往经验，希望能有机会进一步沟通！");
                fallbackSayHi = firstNonBlank(resolvedGreeting, platformGreeting);
            }

            String keyword = strOpt(body, "sampleKeyword");
            if (keyword == null || keyword.isBlank()) {
                keyword = (bossCfg != null && bossCfg.getKeywords() != null && !bossCfg.getKeywords().isEmpty())
                        ? bossCfg.getKeywords().get(0)
                        : "AI应用开发";
            }

            String jobName;
            String jd;
            String sampleSource;
            if (realJob != null) {
                jobName = realJob.getJobName() != null && !realJob.getJobName().isBlank() ? realJob.getJobName() : "未命名岗位";
                jd = realJob.getJobDescription() != null && !realJob.getJobDescription().isBlank()
                        ? realJob.getJobDescription()
                        : "（该岗位库内暂未抓取到完整 JD 正文，仅按岗位标题测试）";
                sampleSource = String.format("真实库内岗位：%s · %s%s",
                        realJob.getCompanyName() != null ? realJob.getCompanyName() : "未知公司",
                        jobName,
                        realJob.getSalary() != null && !realJob.getSalary().isBlank() ? " (" + realJob.getSalary() + ")" : "");
            } else {
                jobName = firstNonBlank(strOpt(body, "sampleJobName"), "高级AI应用开发工程师");
                jd = firstNonBlank(strOpt(body, "sampleJd"),
                        "岗位职责：1. 负责企业级大模型应用、Agent 工作流与 RAG 知识库系统的架构设计与落地；"
                                + "2. 与产品团队协作优化 Prompt、检索召回率与推理耗时。\n"
                                + "任职要求：3年以上后端或全栈研发经验，熟悉 Java/Python/Spring Boot 或大模型工程化落地，周末双休。");
                sampleSource = "内置示例岗位：" + jobName;
            }

            // 2. 校验模板 %s 占位符数量并按实际投递同源方法渲染脱敏 Prompt
            int placeholderCount = countStringPlaceholders(rawPrompt);
            String templateWarning = null;
            if (rawPrompt != null && !rawPrompt.isBlank() && placeholderCount != 5) {
                templateWarning = String.format(
                        "当前模板包含 %d 个 %%s 占位符（标准模板需要 5 个，依次对应：脱敏个人介绍、关键词、岗位名、岗位JD、默认招呼语）",
                        placeholderCount
                );
            }

            String renderedPrompt;
            try {
                renderedPrompt = Boss.buildSanitizedAiGreetingPrompt(
                        rawIntroduce, rawPrompt, keyword, jobName, jd, fallbackSayHi
                );
            } catch (Exception fmtErr) {
                resp.put("success", false);
                resp.put("placeholderCount", placeholderCount);
                resp.put("sampleSource", sampleSource);
                resp.put("message", "提示词模板格式化失败（请检查 %s 占位符数量，若需写百分号请写成 %%）：" + fmtErr.getMessage());
                return ResponseEntity.badRequest().body(resp);
            }

            int maskedCount = countMaskedTokens(renderedPrompt);
            resp.put("sampleSource", sampleSource);
            resp.put("placeholderCount", placeholderCount);
            resp.put("templateWarning", templateWarning);
            resp.put("maskedCount", maskedCount);
            resp.put("renderedPrompt", renderedPrompt);

            boolean invokeLlm = body != null && Boolean.TRUE.equals(body.get("invokeLlm"));
            if (!invokeLlm) {
                resp.put("success", true);
                resp.put("mode", "PREVIEW_ONLY");
                resp.put("message", templateWarning != null
                        ? "已生成脱敏提示词预览（注意：" + templateWarning + "）"
                        : String.format("模板校验通过！已按实际外发逻辑脱敏 %d 处敏感信息（0 Token 消耗）", maskedCount));
                return ResponseEntity.ok(resp);
            }

            // 3. 试跑真实 LLM（优先使用当前表单未保存的网关/模型/强度覆盖值）
            AiService.GatewayConfig gateway = aiService.resolveGateway(strOpt(body, "baseUrl"), strOpt(body, "apiKey"), strOpt(body, "model"));
            String aiProxy = body != null && body.containsKey("aiProxy") ? strOpt(body, "aiProxy") : null;
            String effort = body != null && body.containsKey("reasoningEffort")
                    ? strOpt(body, "reasoningEffort")
                    : (configService != null ? configService.getConfigValue(AiService.CONFIG_KEY_REASONING_EFFORT) : null);

            AiService.AiChatResult chatResult = aiService.sendChatCompletionWithConfig(
                    gateway.baseUrl(), gateway.apiKey(), gateway.model(), aiProxy, effort,
                    null, renderedPrompt, false, 60
            );
            String reply = chatResult.content() != null ? chatResult.content().trim() : "";
            boolean wouldSkip = Boss.isAiRejectResponse(reply);

            resp.put("success", true);
            resp.put("mode", "DRY_RUN_LLM");
            resp.put("generatedGreeting", reply);
            resp.put("wouldSkipJob", wouldSkip);
            resp.put("modelUsed", chatResult.modelUsed());
            resp.put("elapsedMs", chatResult.elapsedMs());
            resp.put("reasoningEffortApplied", chatResult.reasoningEffortApplied());
            resp.put("message", wouldSkip
                    ? "试跑完成：AI 返回了 false（判定该岗位与你的背景不匹配，实际投递时会自动跳过此岗位）"
                    : String.format("试跑成功！模型 %s 生成了 %d 字打招呼语（耗时 %dms，未真实发送给 HR）",
                            chatResult.modelUsed(), reply.length(), chatResult.elapsedMs()));
            return ResponseEntity.ok(resp);
        } catch (Exception e) {
            log.warn("自动打招呼模板试跑失败: {}", e.getMessage());
            resp.put("success", false);
            resp.put("message", com.zeqi.application.util.UserFriendlyErrorTranslator.translate(e, "自动打招呼试跑失败"));
            return ResponseEntity.badRequest().body(resp);
        }
    }

    private static int countStringPlaceholders(String template) {
        if (template == null || template.isBlank()) return 0;
        String strippedEscaped = template.replace("%%", "");
        Matcher m = STRING_PLACEHOLDER_PATTERN.matcher(strippedEscaped);
        int cnt = 0;
        while (m.find()) cnt++;
        return cnt;
    }

    private static int countMaskedTokens(String text) {
        if (text == null || text.isBlank()) return 0;
        Matcher m = MASK_TOKEN_PATTERN.matcher(text);
        int cnt = 0;
        while (m.find()) cnt++;
        return cnt;
    }

    private static String strOpt(Map<String, Object> body, String key) {
        if (body == null || !body.containsKey(key) || body.get(key) == null) return null;
        return String.valueOf(body.get(key));
    }

    private static Long parseLongOpt(Object raw) {
        if (raw == null) return null;
        if (raw instanceof Number n) return n.longValue() > 0 ? n.longValue() : null;
        try {
            long v = Long.parseLong(String.valueOf(raw).trim());
            return v > 0 ? v : null;
        } catch (Exception ignore) {
            return null;
        }
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a.trim();
        return b != null ? b.trim() : "";
    }

    /**
     * AI 文本生成测试接口（GET）
     * 示例：/api/ai/chat?content=你好，帮我写一句简洁的问候语
     */
    @GetMapping("/chat")
    public ResponseEntity<Map<String, Object>> chat(@RequestParam(name = "content") String content) {
        Map<String, Object> response = new HashMap<>();
        try {
            if (content == null || content.trim().isEmpty()) {
                response.put("success", false);
                response.put("message", "content 参数不能为空");
                return ResponseEntity.badRequest().body(response);
            }

            String reply = aiService.sendRequest(content.trim());
            response.put("success", true);
            response.put("data", reply);
            response.put("message", "AI 请求成功");
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("AI 请求失败", e);
            response.put("success", false);
            response.put("message", e.getMessage());
            return ResponseEntity.internalServerError().body(response);
        }
    }
}
