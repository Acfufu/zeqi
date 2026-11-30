package com.zeqi.application.update;

import com.zeqi.application.config.CorsConfig;
import com.zeqi.application.config.ZeQiRuntimeProperties;
import com.zeqi.application.controller.SystemLifecycleController;
import com.zeqi.application.update.UpdateModels.UpdateStatusDto;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 择栖（ZeQi）桌面端自更新本地回环接口。
 */
@Slf4j
@RestController
@RequestMapping("/api/system/update")
@RequiredArgsConstructor
public class UpdateController {

    private final UpdateService updateService;
    private final ZeQiRuntimeProperties runtime;

    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> status(HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> guard = requireLoopback(request);
        if (guard != null) return guard;
        return okWithStatus(updateService.getStatus());
    }

    @PostMapping("/check")
    public ResponseEntity<Map<String, Object>> check(HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> guard = requireLoopback(request);
        if (guard != null) return guard;
        return okWithStatus(updateService.checkForUpdates(true));
    }

    @PostMapping("/download")
    public ResponseEntity<Map<String, Object>> download(HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> guard = requireLoopback(request);
        if (guard != null) return guard;
        try {
            return okWithStatus(updateService.startDownload());
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    @PostMapping("/cancel")
    public ResponseEntity<Map<String, Object>> cancel(HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> guard = requireLoopback(request);
        if (guard != null) return guard;
        return okWithStatus(updateService.cancelDownload());
    }

    @PostMapping("/apply")
    public ResponseEntity<Map<String, Object>> apply(
            @RequestBody(required = false) Map<String, Object> body,
            HttpServletRequest request
    ) {
        ResponseEntity<Map<String, Object>> guard = requireLoopback(request);
        if (guard != null) return guard;
        Object modeValue = body != null ? body.get("mode") : null;
        if (!"NOW".equals(modeValue) && !"NEXT_BOOT".equals(modeValue)) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "请选择立即更新或下次启动时更新"));
        }
        String mode = (String) modeValue;
        try {
            Map<String, Object> res = updateService.applyUpdate(mode);
            HttpStatus status = "NOW".equalsIgnoreCase(mode) ? HttpStatus.ACCEPTED : HttpStatus.OK;
            return ResponseEntity.status(status).body(res);
        } catch (UpdateService.BusyTaskException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "success", false,
                    "busy", true,
                    "message", e.getMessage()
            ));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.warn("准备应用更新失败", e);
            return ResponseEntity.internalServerError().body(Map.of(
                    "success", false,
                    "message", "无法准备更新，当前安装已保留。可在日志中查看详情。"
            ));
        }
    }

    @PostMapping("/dismiss-outcome")
    public ResponseEntity<Map<String, Object>> dismissOutcome(HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> guard = requireLoopback(request);
        if (guard != null) return guard;
        updateService.dismissLastOutcome();
        return okWithStatus(updateService.getStatus());
    }

    @PostMapping("/settings")
    public ResponseEntity<Map<String, Object>> settings(
            @RequestBody(required = false) Map<String, Object> body, HttpServletRequest request
    ) {
        var guard = requireLoopback(request);
        if (guard != null) return guard;
        if (body == null || !(body.get("autoCheckEnabled") instanceof Boolean enabled)) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "请选择是否自动检查更新"));
        }
        try {
            return okWithStatus(updateService.setAutoCheck(enabled));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.warn("保存自动检查更新设置失败", e);
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "保存失败，请重试"));
        }
    }

    private ResponseEntity<Map<String, Object>> requireLoopback(HttpServletRequest request) {
        URI host = loopbackUri(request.getScheme() + "://" + request.getHeader("Host"));
        String rawOrigin = request.getHeader("Origin");
        URI origin = rawOrigin != null ? loopbackUri(rawOrigin) : null;
        boolean sameOrigin = host != null && origin != null
                && host.getScheme().equalsIgnoreCase(origin.getScheme())
                && host.getHost().equalsIgnoreCase(origin.getHost())
                && effectivePort(host) == effectivePort(origin);
        boolean trustedDevOrigin = rawOrigin != null && runtime.getResolvedRunMode() == ZeQiRuntimeProperties.RunMode.DEV
                && CorsConfig.UPDATE_DEV_ORIGINS.contains(rawOrigin);
        if (!SystemLifecycleController.isLoopbackAddress(request.getRemoteAddr()) || host == null
                || (rawOrigin != null && !sameOrigin && !trustedDevOrigin)
                || ("POST".equals(request.getMethod()) && !"1".equals(request.getHeader("X-ZeQi-Request")))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "success", false,
                    "message", "请从本机择栖工作台操作更新"
            ));
        }
        return null;
    }

    private static URI loopbackUri(String value) {
        try {
            URI uri = URI.create(value);
            if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme())) return null;
            if (uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || !uri.getRawPath().isEmpty()) return null;
            return switch (uri.getHost().toLowerCase(java.util.Locale.ROOT)) {
                case "localhost", "127.0.0.1", "[::1]", "::1" -> uri;
                default -> null;
            };
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static int effectivePort(URI uri) {
        return uri.getPort() >= 0 ? uri.getPort() : ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);
    }

    private static ResponseEntity<Map<String, Object>> okWithStatus(UpdateStatusDto dto) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", true);
        body.put("update", dto);
        return ResponseEntity.ok(body);
    }
}
