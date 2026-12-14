package com.zeqi.application.controller;

import com.zeqi.application.scoring.service.OverviewService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 首页行动指挥台聚合总览控制器。
 */
@RestController
@CrossOrigin(origins = "*")
@RequestMapping("/api/overview")
@RequiredArgsConstructor
public class OverviewController {

    private final OverviewService overviewService;

    @GetMapping("/summary")
    public ResponseEntity<Map<String, Object>> getHomeOverview(
            @RequestParam(value = "trackId", required = false) Long trackId,
            @RequestParam(value = "refresh", defaultValue = "false") boolean refresh
    ) {
        return ResponseEntity.ok(overviewService.getHomeOverview(trackId, refresh));
    }

    @GetMapping("/monitor-status")
    public ResponseEntity<Map<String, Object>> getMonitorStatusSummary() {
        return ResponseEntity.ok(overviewService.getMonitorStatusSummary());
    }
}
