package com.zeqi.worker.boss;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Response;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BossLatestSortSwitchTest {

    private static Map<String, Map<String, Boss.ListCardSnapshot>> initialSnapshots() {
        Map<String, Map<String, Boss.ListCardSnapshot>> map = new ConcurrentHashMap<>();
        Map<String, Boss.ListCardSnapshot> inner = new ConcurrentHashMap<>();
        inner.put("old1:u1", new Boss.ListCardSnapshot("old1", "u1", "旧推荐岗", "10-15K", "3-5年", "本科", null, null, null));
        map.put("old1", inner);
        return map;
    }

    @Test
    void fallsBackGracefullyWhenLatestSortControlNotFound() {
        Page page = mock(Page.class);
        when(page.evaluate(Boss.LATEST_SORT_PROBE_SCRIPT)).thenReturn("{\"status\":\"NOT_FOUND\"}");

        Boss boss = new Boss(null, null, null);
        boss.setPage(page);
        var snaps = initialSnapshots();

        assertFalse(boss.trySwitchToLatestSort("Java", snaps));
        assertTrue(snaps.containsKey("old1"), "未找到最新排序控件时应保留原列表抓包快照");
        verify(page, never()).waitForResponse(any(Predicate.class), any(Page.WaitForResponseOptions.class), any(Runnable.class));
    }

    @Test
    void returnsTrueWithoutClickingWhenAlreadyActive() {
        Page page = mock(Page.class);
        when(page.evaluate(Boss.LATEST_SORT_PROBE_SCRIPT)).thenReturn("{\"status\":\"ALREADY_ACTIVE\",\"label\":\"最新\"}");

        Boss boss = new Boss(null, null, null);
        boss.setPage(page);
        var snaps = initialSnapshots();

        assertTrue(boss.trySwitchToLatestSort("Java", snaps));
        assertTrue(snaps.containsKey("old1"));
        verify(page, never()).waitForResponse(any(Predicate.class), any(Page.WaitForResponseOptions.class), any(Runnable.class));
    }

    @Test
    void clicksControlRefreshesSnapshotsAndReturnsTrueOnJobListResponse() {
        Page page = mock(Page.class);
        Locator locator = mock(Locator.class);
        Response response = mock(Response.class);
        when(page.evaluate(Boss.LATEST_SORT_PROBE_SCRIPT)).thenReturn("{\"status\":\"FOUND\",\"label\":\"最新\"}");
        when(page.locator("[data-zeqi-latest-sort-target='1']")).thenReturn(locator);
        when(locator.first()).thenReturn(locator);
        when(page.url()).thenReturn("https://www.zhipin.com/web/geek/jobs?query=Java");
        when(response.status()).thenReturn(200);
        when(response.text()).thenReturn("""
                {
                  "zpData": {
                    "jobList": [
                      {
                        "encryptJobId": "new1",
                        "encryptBossId": "u2",
                        "jobName": "最新Java岗",
                        "salaryDesc": "15-20K",
                        "jobExperience": "3-5年",
                        "jobDegree": "本科"
                      }
                    ]
                  }
                }
                """);
        when(page.waitForResponse(any(Predicate.class), any(Page.WaitForResponseOptions.class), any(Runnable.class)))
                .thenAnswer(inv -> {
                    Runnable action = inv.getArgument(2);
                    action.run();
                    return response;
                });

        Boss boss = new Boss(null, null, null);
        boss.setPage(page);
        var snaps = initialSnapshots();

        assertTrue(boss.trySwitchToLatestSort("Java", snaps));
        verify(locator).click(any(Locator.ClickOptions.class));
        assertFalse(snaps.containsKey("old1"), "切排序成功后应以新列表快照替换旧快照");
        assertTrue(snaps.containsKey("new1"), "应收集切换排序后返回的新列表快照");
    }

    @Test
    void restoresBackupSnapshotsAndFallsBackWhenResponseTimesOutAndNotActive() {
        Page page = mock(Page.class);
        Locator locator = mock(Locator.class);
        when(page.evaluate(Boss.LATEST_SORT_PROBE_SCRIPT))
                .thenReturn("{\"status\":\"FOUND\",\"label\":\"最新\"}")
                .thenReturn("{\"status\":\"FOUND\",\"label\":\"最新\"}");
        when(page.locator("[data-zeqi-latest-sort-target='1']")).thenReturn(locator);
        when(locator.first()).thenReturn(locator);
        when(page.url()).thenReturn("https://www.zhipin.com/web/geek/jobs?query=Java");
        when(page.waitForResponse(any(Predicate.class), any(Page.WaitForResponseOptions.class), any(Runnable.class)))
                .thenThrow(new RuntimeException("Timeout 8000ms exceeded"));

        Boss boss = new Boss(null, null, null);
        boss.setPage(page);
        var snaps = initialSnapshots();

        assertFalse(boss.trySwitchToLatestSort("Java", snaps));
        assertTrue(snaps.containsKey("old1"), "切换超时且未激活时应恢复旧快照");
    }

    @Test
    void treatsAsSwitchedWhenButtonBecomesActiveAfterWaitTimeout() {
        Page page = mock(Page.class);
        Locator locator = mock(Locator.class);
        when(page.evaluate(Boss.LATEST_SORT_PROBE_SCRIPT))
                .thenReturn("{\"status\":\"FOUND\",\"label\":\"最新\"}")
                .thenReturn("{\"status\":\"ALREADY_ACTIVE\",\"label\":\"最新\"}");
        when(page.locator("[data-zeqi-latest-sort-target='1']")).thenReturn(locator);
        when(locator.first()).thenReturn(locator);
        when(page.url()).thenReturn("https://www.zhipin.com/web/geek/jobs?query=Java");
        when(page.waitForResponse(any(Predicate.class), any(Page.WaitForResponseOptions.class), any(Runnable.class)))
                .thenThrow(new RuntimeException("Timeout 8000ms exceeded"));

        Boss boss = new Boss(null, null, null);
        boss.setPage(page);
        var snaps = initialSnapshots();

        assertTrue(boss.trySwitchToLatestSort("Java", snaps));
    }

    @Test
    void fallsBackAndRestoresSnapshotsWhenJobListResponseReturnsHttp500() {
        Page page = mock(Page.class);
        Locator locator = mock(Locator.class);
        Response response = mock(Response.class);
        when(page.evaluate(Boss.LATEST_SORT_PROBE_SCRIPT)).thenReturn("{\"status\":\"FOUND\",\"label\":\"最新\"}");
        when(page.locator("[data-zeqi-latest-sort-target='1']")).thenReturn(locator);
        when(locator.first()).thenReturn(locator);
        when(page.url()).thenReturn("https://www.zhipin.com/web/geek/jobs?query=Java");
        when(response.status()).thenReturn(500);
        when(response.text()).thenReturn("Internal Server Error");
        when(page.waitForResponse(any(Predicate.class), any(Page.WaitForResponseOptions.class), any(Runnable.class)))
                .thenAnswer(inv -> {
                    Runnable action = inv.getArgument(2);
                    action.run();
                    return response;
                });

        Boss boss = new Boss(null, null, null);
        boss.setPage(page);
        var snaps = initialSnapshots();

        assertFalse(boss.trySwitchToLatestSort("Java", snaps));
        assertTrue(snaps.containsKey("old1"), "切排序接口返回 500 时应恢复原列表快照并回退推荐排序");
    }

    @Test
    void fallsBackAndRestoresSnapshotsWhenJobListResponseReturnsErrorCode() {
        Page page = mock(Page.class);
        Locator locator = mock(Locator.class);
        Response response = mock(Response.class);
        when(page.evaluate(Boss.LATEST_SORT_PROBE_SCRIPT)).thenReturn("{\"status\":\"FOUND\",\"label\":\"最新\"}");
        when(page.locator("[data-zeqi-latest-sort-target='1']")).thenReturn(locator);
        when(locator.first()).thenReturn(locator);
        when(page.url()).thenReturn("https://www.zhipin.com/web/geek/jobs?query=Java");
        when(response.status()).thenReturn(200);
        when(response.text()).thenReturn("{\"code\":37,\"message\":\"风控校验\"}");
        when(page.waitForResponse(any(Predicate.class), any(Page.WaitForResponseOptions.class), any(Runnable.class)))
                .thenAnswer(inv -> {
                    Runnable action = inv.getArgument(2);
                    action.run();
                    return response;
                });

        Boss boss = new Boss(null, null, null);
        boss.setPage(page);
        var snaps = initialSnapshots();

        assertFalse(boss.trySwitchToLatestSort("Java", snaps));
        assertTrue(snaps.containsKey("old1"), "切排序接口业务码非 0 时应恢复原列表快照并回退推荐排序");
    }
}
