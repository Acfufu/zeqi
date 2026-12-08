package com.zeqi.application.wpin.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zeqi.application.scoring.service.OverseasLocationCatalog;
import com.zeqi.application.wpin.dto.WpinModels.WpinConfigDto;
import com.zeqi.application.wpin.service.WpinService;
import com.zeqi.worker.dto.JobProgressMessage;
import com.zeqi.worker.wpin.WpinMonitorScheduler;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.apache.catalina.connector.ClientAbortException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * M6：外聘网（wpin）第 6 平台 REST 控制器（免登录跨境/出海岗位采集、配置与 SSE 实时进度）。
 */
@Slf4j
@RestController
@RequestMapping("/api/wpin")
@CrossOrigin(origins = "*")
public class WpinController {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Autowired
    private WpinService wpinService;

    @Autowired
    private WpinMonitorScheduler monitorScheduler;

    private final List<SseEmitter> progressEmitters = new CopyOnWriteArrayList<>();

    @PostConstruct
    void bindBroadcaster() {
        if (monitorScheduler != null) {
            monitorScheduler.setDefaultProgressBroadcaster(this::broadcastProgress);
        }
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamProgress() {
        SseEmitter emitter = new SseEmitter(0L);
        progressEmitters.add(emitter);
        emitter.onCompletion(() -> progressEmitters.remove(emitter));
        emitter.onTimeout(() -> progressEmitters.remove(emitter));
        emitter.onError(e -> progressEmitters.remove(emitter));
        try {
            emitter.send(SseEmitter.event().name("connected").data(Map.of("message", "已连接到外聘网采集进度推送")));
        } catch (IOException e) {
            log.debug("发送外聘网 SSE 连接消息失败: {}", e.getMessage());
        }
        return emitter;
    }

    public void broadcastProgress(JobProgressMessage message) {
        List<SseEmitter> dead = new CopyOnWriteArrayList<>();
        for (SseEmitter emitter : progressEmitters) {
            try {
                emitter.send(SseEmitter.event().name("progress").data(OBJECT_MAPPER.writeValueAsString(message)));
            } catch (Exception e) {
                if (isClientDisconnect(e)) {
                    try { emitter.complete(); } catch (Exception ignored) {}
                }
                dead.add(emitter);
            }
        }
        progressEmitters.removeAll(dead);
    }

    @Scheduled(fixedRate = 25000)
    public void sendHeartbeat() {
        if (progressEmitters.isEmpty()) return;
        List<SseEmitter> dead = new CopyOnWriteArrayList<>();
        for (SseEmitter emitter : progressEmitters) {
            try {
                emitter.send(SseEmitter.event().name("ping").data("keepalive"));
            } catch (Exception e) {
                dead.add(emitter);
            }
        }
        progressEmitters.removeAll(dead);
    }

    @PreDestroy
    public void shutdownEmitters() {
        for (SseEmitter emitter : progressEmitters) {
            try { emitter.complete(); } catch (Exception ignored) {}
        }
        progressEmitters.clear();
    }

    @GetMapping("/config")
    public ResponseEntity<Map<String, Object>> getConfig() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", true);
        body.put("data", wpinService.getConfig());
        body.put("continentFilters", OverseasLocationCatalog.listContinentFilters());
        return ResponseEntity.ok(body);
    }

    @PostMapping("/config")
    public ResponseEntity<Map<String, Object>> saveConfig(@RequestBody(required = false) WpinConfigDto dto) {
        WpinConfigDto saved = wpinService.saveConfig(dto);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", true);
        body.put("message", "外聘网采集配置已保存");
        body.put("data", saved);
        return ResponseEntity.ok(body);
    }

    @GetMapping("/monitor/status")
    public ResponseEntity<Map<String, Object>> getMonitorStatus() {
        return ResponseEntity.ok(monitorScheduler.getStatusSnapshot());
    }

    @PostMapping({"/monitor/run-now", "/monitor/scan-now", "/start"})
    public ResponseEntity<Map<String, Object>> runNow(@RequestBody(required = false) Map<String, Object> payload) {
        Long trackId = payload != null && payload.get("trackId") instanceof Number n ? n.longValue() : null;
        boolean started = monitorScheduler.runNowAsync(trackId, "MANUAL");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", started);
        body.put("message", started
                ? "已启动外聘网海外岗位采集（免登录受控浏览器）"
                : "当前已有采集任务运行中或浏览器槽位正被其他平台占用");
        return ResponseEntity.ok(body);
    }

    @PostMapping("/monitor/resume")
    public ResponseEntity<Map<String, Object>> resumeAfterRisk(@RequestBody(required = false) Map<String, Object> payload) {
        monitorScheduler.resumeFromRisk();
        boolean started = monitorScheduler.runNowAsync(null, "MANUAL");
        return ResponseEntity.ok(Map.of(
                "success", true,
                "started", started,
                "message", started ? "已解除验证暂停并继续采集外聘网岗位" : "已解除验证暂停，可随时点击立即扫描"
        ));
    }

    @PostMapping("/stop")
    public ResponseEntity<Map<String, Object>> stop() {
        boolean stopped = monitorScheduler.requestStop();
        return ResponseEntity.ok(Map.of(
                "success", stopped,
                "message", stopped ? "已发送安全停止信号，等待当前页面完成" : "当前无正在运行的外聘网采集任务"
        ));
    }

    private static boolean isClientDisconnect(Throwable t) {
        Throwable cur = t;
        while (cur != null) {
            if (cur instanceof ClientAbortException || cur instanceof AsyncRequestNotUsableException) return true;
            cur = cur.getCause();
        }
        return false;
    }
}
