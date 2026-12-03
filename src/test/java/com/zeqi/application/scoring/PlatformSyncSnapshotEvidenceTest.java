package com.zeqi.application.scoring;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.PlaywrightException;
import com.zeqi.application.config.CorsConfig;
import com.zeqi.application.config.ZeQiRuntimeProperties;
import com.zeqi.application.scoring.controller.PlatformExpectationController;
import com.zeqi.application.scoring.dto.PlatformResumeModels;
import com.zeqi.application.scoring.service.PlatformExpectationService;
import com.zeqi.application.service.PlatformRiskCooldown;
import com.zeqi.worker.job51.Job51PlatformFeedProvider;
import com.zeqi.worker.job51.Job51PlatformResumeProvider;
import com.zeqi.worker.liepin.LiepinPlatformFeedProvider;
import com.zeqi.worker.liepin.LiepinPlatformResumeProvider;
import com.zeqi.worker.manager.PlaywrightManager;
import com.zeqi.worker.utils.PlatformFeedSnapshots;
import com.zeqi.worker.utils.PlatformWebReadUtils;
import com.zeqi.worker.utils.PlatformWebReadUtils.CapturedJson;
import com.zeqi.worker.zhilian.ZhilianPlatformFeedProvider;
import com.zeqi.worker.zhilian.ZhilianPlatformResumeProvider;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;

class PlatformSyncSnapshotEvidenceTest {

    @Test
    void expectationsRequireBusinessSuccessAndAnIdentifiableList() {
        assertNull(Job51PlatformFeedProvider.parseExpectationResponse(new CapturedJson(
                "https://we.51job.com/api/notifications", "{\"status\":\"1\",\"resultbody\":[]}")));
        assertNull(LiepinPlatformFeedProvider.parseExpectationResponse(new CapturedJson(
                "https://c.liepin.com/api/expect/list", "{\"flag\":1,\"code\":500,\"data\":[]}")));
        assertNull(LiepinPlatformFeedProvider.parseExpectationResponse(new CapturedJson(
                "https://c.liepin.com/api/expect/list", "{\"flag\":1,\"data\":{\"flag\":0,\"data\":[]}}")));
        assertNull(ZhilianPlatformFeedProvider.parseExpectationResponse(new CapturedJson(
                "https://i.zhaopin.com.example.invalid/api/expect/list", "{\"code\":200,\"data\":{\"intentionList\":[]}}")));
        assertNull(ZhilianPlatformFeedProvider.parseExpectationResponse(new CapturedJson(
                "https://i.zhaopin.com/api/expect/list", "{\"data\":{\"intentionList\":[]}}")));

        var empty = Job51PlatformFeedProvider.parseExpectationResponse(new CapturedJson(
                "https://we.51job.com/api/resume/detail", "{\"status\":\"1\",\"resultbody\":{\"intentionList\":[],\"total\":0}}"));
        assertNotNull(empty);
        assertTrue(empty.isEmpty());
        assertTrue(empty.authoritativeComplete());

        var partial = LiepinPlatformFeedProvider.parseExpectationResponse(new CapturedJson(
                "https://c.liepin.com/api/expect/list", """
                {"flag":1,"data":{"expectList":[{"expectId":"x1","jobTitle":"设计师","cityName":"上海"},null]}}
                """));
        assertNotNull(partial);
        assertEquals(1, partial.items().size());
        assertFalse(partial.authoritativeComplete());
    }

    @Test
    void allExpectationProvidersUseOuterAndInnerPaginationAndRequireTerminationEvidence() {
        String row = "{\"expectId\":\"exp1\",\"jobTitle\":\"设计师\",\"cityName\":\"上海\"}";
        record Provider(String url, String body, Function<CapturedJson, PlatformFeedSnapshots.ExpectationSnapshot> parser) {}
        for (Provider provider : List.of(
                new Provider("https://we.51job.com/api/resume/detail",
                        "{\"status\":\"1\",\"resultbody\":{\"intentionList\":[%s]}}", Job51PlatformFeedProvider::parseExpectationResponse),
                new Provider("https://c.liepin.com/api/expect/list",
                        "{\"flag\":1,\"data\":{\"expectList\":[%s]}}", LiepinPlatformFeedProvider::parseExpectationResponse),
                new Provider("https://i.zhaopin.com/api/expect/list",
                        "{\"code\":200,\"data\":{\"intentionList\":[%s]}}", ZhilianPlatformFeedProvider::parseExpectationResponse))) {
            String body = provider.body().formatted(row);
            assertFalse(provider.parser().apply(new CapturedJson(provider.url(), body)).authoritativeComplete());
            String complete = body.replace("]}}", "],\"pageSize\":5,\"totalCount\":1}}");
            var full = provider.parser().apply(new CapturedJson(provider.url(), complete));
            assertEquals(1, full.items().size());
            assertTrue(full.authoritativeComplete());
            for (String query : List.of("?page=2", "?offset=20", "?cursor=previous")) {
                assertFalse(provider.parser().apply(new CapturedJson(provider.url() + query, complete)).authoritativeComplete());
            }
            for (String outer : List.of("\"total\":3", "\"hasMore\":true", "\"hasNextPage\":true",
                    "\"totalPages\":2", "\"nextPageToken\":\"next\"", "\"pageInfo\":{\"currentPage\":2}")) {
                var partial = provider.parser().apply(new CapturedJson(provider.url(), "{" + outer + "," + complete.substring(1)));
                assertEquals(1, partial.items().size());
                assertFalse(partial.authoritativeComplete(), outer);
            }
            assertFalse(provider.parser().apply(new CapturedJson(provider.url(), body.replace(row, ""))).authoritativeComplete());
        }
    }

    @Test
    void malformedUrlWithUnescapedQueryCharactersDoesNotThrowAndStillDetectsPagination() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var root = mapper.readTree("{\"data\":{\"expectList\":[{\"expectId\":\"exp1\"}],\"totalCount\":1,\"pageSize\":5}}");
        var data = root.get("data");
        var arr = data.get("expectList");
        Function<com.fasterxml.jackson.databind.JsonNode, com.zeqi.application.scoring.dto.PlatformExpectationModels.DetectedExpectation> parseRow =
                n -> new com.zeqi.application.scoring.dto.PlatformExpectationModels.DetectedExpectation(
                        n.get("expectId").asText(), "设计师", "设计师", null, "上海", null, null, null, null);

        var laterPage = PlatformFeedSnapshots.parseExpectationLists(root, data,
                "https://c.liepin.com/api/expect/list?filter=a|b&tag=[1]&page=2#frag", List.of(arr), true, parseRow);
        assertEquals(1, laterPage.items().size());
        assertFalse(laterPage.authoritativeComplete());

        var firstPage = PlatformFeedSnapshots.parseExpectationLists(root, data,
                "https://c.liepin.com/api/expect/list?filter=a|b&page=1", List.of(arr), true, parseRow);
        assertEquals(1, firstPage.items().size());
        assertTrue(firstPage.authoritativeComplete());
    }

    @Test
    void favoriteRemovalRequiresRecognizedApiAndACompleteFirstPage() {
        String body = """
                {"status":"1","resultbody":{"jobList":[{"jobId":"99887766","jobName":"电商运营主管"}],"totalCount":1}}
                """;
        for (String url : List.of("https://we.51job.com/api/jobs/search?favorite=1",
                "https://we.51job.com.example.invalid/api/favorites",
                "https://we.51job.com/api/favorites/recommend")) {
            assertNull(Job51PlatformFeedProvider.parseFavoriteResponse(new CapturedJson(url, body)));
        }
        var trusted = new CapturedJson("https://we.51job.com/api/favorites/list?page=1", body);
        assertTrue(PlatformFeedSnapshots.readCapturedFavorites(List.of(trusted),
                Job51PlatformFeedProvider::parseFavoriteResponse).confirmedApiOk());
        var lastPageOnly = new CapturedJson("https://we.51job.com/api/favorites/list?page=2", body);
        assertFalse(PlatformFeedSnapshots.readCapturedFavorites(List.of(lastPageOnly),
                Job51PlatformFeedProvider::parseFavoriteResponse).confirmedApiOk());
        var missingPagination = new CapturedJson(trusted.url(), body.replace(",\"totalCount\":1", ""));
        assertFalse(PlatformFeedSnapshots.readCapturedFavorites(List.of(missingPagination),
                Job51PlatformFeedProvider::parseFavoriteResponse).confirmedApiOk());
        var brokenRow = new CapturedJson(trusted.url(), body.replace("}],", "},null],"));
        var partial = PlatformFeedSnapshots.readCapturedFavorites(List.of(brokenRow),
                Job51PlatformFeedProvider::parseFavoriteResponse);
        assertFalse(partial.confirmedApiOk());
        assertEquals(1, partial.items().size());

        var empty = new CapturedJson("https://i.zhaopin.com/api/position/collect",
                "{\"code\":200,\"data\":{\"collectList\":[],\"total\":0}}");
        assertTrue(PlatformFeedSnapshots.readCapturedFavorites(List.of(empty),
                ZhilianPlatformFeedProvider::parseFavoriteResponse).confirmedApiOk());
    }

    @Test
    void announcementAndOverviewDoNotQualifyAsAResume() {
        String announcement = "本平台计划于本周五晚间进行账户系统升级，期间部分服务可能暂停。"
                + "请妥善保管账号与密码，工作人员不会主动索取个人信息。感谢各位用户的理解与支持。";
        assertNull(ZhilianPlatformResumeProvider.parseResumeResponse(new CapturedJson(
                "https://i.zhaopin.com/api/profile", "{\"code\":200,\"data\":{\"summary\":\"" + announcement + "\"}}")));
        assertNull(Job51PlatformResumeProvider.parseResumeResponse(new CapturedJson(
                "https://we.51job.com/api/resume/center", "{\"status\":\"1\",\"resultbody\":{\"summary\":\"" + announcement + "\"}}")));
        assertNull(LiepinPlatformResumeProvider.parseResumeResponse(new CapturedJson(
                "https://c.liepin.com/api-batch/parallel", "{\"flag\":1,\"data\":[{\"data\":{\"introduce\":\"" + announcement + "\"}}]}")));
        assertNull(PlatformWebReadUtils.cleanResumeDomLines(
                List.of("简历中心", "教育经历", "工作经历", announcement), "在线简历"));

        String resume = """
                {"code":200,"data":{"userInfo":{"educationName":"本科"},
                  "selfEvaluation":"长期从事社区运营，负责内容策略、用户增长和活动策划。",
                  "skillList":["内容运营","数据分析"]}}
                """;
        assertNotNull(ZhilianPlatformResumeProvider.parseResumeResponse(new CapturedJson(
                "https://i.zhaopin.com/api/resume/detail", resume)));
        assertNull(ZhilianPlatformResumeProvider.parseResumeResponse(new CapturedJson(
                "https://i.zhaopin.com/api/notifications?resume=true", resume)));
        assertNull(ZhilianPlatformResumeProvider.parseResumeResponse(new CapturedJson(
                "https://i.zhaopin.com/api/resume/detail", resume.replace("\"code\":200", "\"code\":500"))));
    }

    @Test
    void job51ModernNavigationFailureTriesClassicAndReportsLoginRedirect() {
        PlaywrightManager manager = mock(PlaywrightManager.class);
        Page page = mock(Page.class);
        AtomicReference<String> location = new AtomicReference<>("about:blank");
        when(manager.isLoggedIn("51job")).thenReturn(true);
        when(page.url()).thenAnswer(invocation -> location.get());
        when(page.navigate(anyString(), any(Page.NavigateOptions.class))).thenAnswer(invocation -> {
            String target = invocation.getArgument(0);
            if (!target.contains("standard_resume.php")) throw new PlaywrightException("navigation timeout");
            location.set("https://login.51job.com/login");
            return null;
        });
        when(manager.<PlatformResumeModels.PlatformResumeFetchResult>callWithReadOnlyTab(eq("51job"), any()))
                .thenAnswer(invocation -> {
                    Function<Page, PlatformResumeModels.PlatformResumeFetchResult> action = invocation.getArgument(1);
                    return action.apply(page);
                });

        var result = new Job51PlatformResumeProvider(manager).fetchOnlineResume("job51");
        assertEquals(PlatformResumeModels.STATUS_NOT_LOGGED_IN, result.status());
        verify(page, times(2)).navigate(anyString(), any(Page.NavigateOptions.class));
    }

    @Test
    void liepinTriesAnotherResumeUrlAfterTimeoutAndStopsOnChallenge() {
        PlaywrightManager manager = mock(PlaywrightManager.class);
        Page page = mock(Page.class);
        AtomicReference<String> location = new AtomicReference<>("about:blank");
        when(manager.isLoggedIn("liepin")).thenReturn(true);
        when(page.url()).thenAnswer(inv -> location.get());
        when(page.navigate(anyString(), any(Page.NavigateOptions.class))).thenAnswer(inv -> {
            String url = inv.getArgument(0);
            location.set(url.endsWith("/edit") ? url : "https://safe.liepin.com/captcha");
            throw new PlaywrightException("navigation timeout");
        });
        when(manager.<PlatformResumeModels.PlatformResumeFetchResult>callWithReadOnlyTab(eq("liepin"), any()))
                .thenAnswer(inv -> inv.<Function<Page, PlatformResumeModels.PlatformResumeFetchResult>>getArgument(1).apply(page));
        PlatformRiskCooldown cooldown = mock(PlatformRiskCooldown.class);
        var provider = new LiepinPlatformResumeProvider(manager);
        ReflectionTestUtils.setField(provider, "platformRiskCooldown", cooldown);

        assertEquals(PlatformResumeModels.STATUS_RISK_PAUSED, provider.fetchOnlineResume("liepin").status());
        verify(page).navigate(eq("https://c.liepin.com/resume/edit"), any(Page.NavigateOptions.class));
        verify(page).navigate(eq("https://c.liepin.com/resume/getresumelist"), any(Page.NavigateOptions.class));
        verify(page, times(2)).navigate(anyString(), any(Page.NavigateOptions.class));
        verify(cooldown).recordPause(eq("liepin"), any());
    }

    @RestController
    static class LocalApiStub {
        @GetMapping({"/api/config", "/api/resumes"})
        String read() { return "test"; }
    }

    @Test
    void corsRejectsUntrustedOriginsAndAcceptsLoopbackAndTauri() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new LocalApiStub())
                .addFilters(new CorsConfig().corsFilter(new ZeQiRuntimeProperties())).build();
        for (String endpoint : List.of("/api/config", "/api/resumes")) {
            for (String origin : List.of("https://evil.example", "http://localhost.evil.example:6866")) {
                mvc.perform(get(endpoint).header("Origin", origin)).andExpect(status().isForbidden())
                        .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
            }
            for (String origin : List.of("http://localhost:6866", "http://localhost",
                    "https://127.0.0.1:9443", "http://[::1]:9527", "tauri://localhost", "https://tauri.localhost")) {
                mvc.perform(get(endpoint).header("Origin", origin).with(request -> {
                            request.setServerPort(9527);
                            return request;
                        })).andExpect(status().isOk())
                        .andExpect(header().string("Access-Control-Allow-Origin", origin));
            }
        }
    }

    @Test
    void expectationAndBothFavoriteRoutesRequireTrustedLocalRequests() throws Exception {
        PlatformExpectationService service = mock(PlatformExpectationService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new PlatformExpectationController(service))
                .addFilters(new CorsConfig().corsFilter(new ZeQiRuntimeProperties())).build();

        mvc.perform(get("/api/platforms/zhilian/expectations").header("Origin", "https://untrusted.invalid"))
                .andExpect(status().isForbidden());
        for (String route : List.of("/api/platforms/liepin/expectations/detect",
                "/api/platforms/liepin/favorites/sync", "/api/liepin/sync-favorites")) {
            mvc.perform(post(route).header("Origin", "https://untrusted.invalid"))
                    .andExpect(status().isForbidden());
            mvc.perform(post(route).with(request -> {
                request.setRemoteAddr("192.0.2.55");
                return request;
            })).andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
        mvc.perform(post("/api/platforms/liepin/expectations/detect").header("Origin", "https://tauri.localhost"))
                .andExpect(status().isOk());
        verify(service).detectAndSync("liepin", false);
    }
}
