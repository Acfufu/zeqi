package com.zeqi.application.soe;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zeqi.application.soe.collector.DayeeWecruitSoeCollector;
import com.zeqi.application.soe.collector.HtmlNoticeAndRssCollector;
import com.zeqi.application.soe.collector.IguopinSoeCollector;
import com.zeqi.application.soe.collector.Ncss24365SoeCollector;
import com.zeqi.application.soe.collector.SoeCollector.CollectedSoeItem;
import com.zeqi.application.soe.dto.SoeModels;
import com.zeqi.application.soe.dto.SoeModels.SourceItemView;
import com.zeqi.application.soe.service.SoeService;
import com.zeqi.application.soe.service.SoeSourceCatalogService;
import com.zeqi.application.soe.service.SoeSourceValidator;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SoeCollectorRegressionTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void rawPageSizeKeepsPaginationAfterEveryFirstPageJobWasFiltered() throws Exception {
        HttpClient iguopin = mock(HttpClient.class);
        HttpClient dayee = mock(HttpClient.class);
        var config = SoeService.defaultConfigDto();
        config.setRecruitmentTypes(List.of(SoeModels.RECRUIT_SOCIAL));
        config.setIguopinMaxScanPerCity(40);
        config.setAtsMaxJobsPerSource(60);
        var igFirst = Map.of("job_id", "ig-campus", "job_name", "技术校招", "company_name", "示例单位", "is_graduates", true);
        var igSecond = Map.of("job_id", "ig-social", "job_name", "会计社招", "company_name", "示例单位");
        var dyFirst = Map.of("postId", "dy-campus", "postName", "技术校招");
        var dySecond = Map.of("postId", "dy-social", "postName", "会计社招");
        var igFirstResponse = jsonResponse(Map.of("code", 200, "data", Map.of("list", Collections.nCopies(20, igFirst))));
        var igSecondResponse = jsonResponse(Map.of("code", 200, "data", Map.of("list", List.of(igSecond))));
        var dyFirstResponse = jsonResponse(Map.of("code", 0, "data", Map.of("pageData", Collections.nCopies(30, dyFirst))));
        var dySecondResponse = jsonResponse(Map.of("code", 0, "data", Map.of("pageData", List.of(dySecond))));
        try (var transport = mockStatic(SoeSourceValidator.class)) {
            String tenant = "SU641234567890abcdef1234";
            transport.when(() -> SoeSourceValidator.parseAndValidateDayeeTenant(tenant)).thenReturn(tenant);
            transport.when(() -> SoeSourceValidator.sendPublic(eq(iguopin), any(HttpRequest.class)))
                    .thenReturn(igFirstResponse, igSecondResponse);
            transport.when(() -> SoeSourceValidator.sendPublic(eq(dayee), any(HttpRequest.class)))
                    .thenReturn(dyFirstResponse, dySecondResponse);

            assertEquals(List.of("iguopin:ig-social"), new IguopinSoeCollector(iguopin).collect(
                    SourceItemView.builder().id("ig").build(), config, List.of("南宁"), List.of(), () -> false)
                    .stream().map(CollectedSoeItem::getJobKey).toList());
            assertEquals(List.of("dayee:" + tenant + ":dy-social"), new DayeeWecruitSoeCollector(dayee).collect(
                    SourceItemView.builder().id("dy").tenant(tenant).build(), config, List.of(), List.of(), () -> false)
                    .stream().map(CollectedSoeItem::getJobKey).toList());
        }
    }

    @Test
    void unrecognizedCityMakesNoOutboundRequest() {
        HttpClient http = mock(HttpClient.class);
        var source = SourceItemView.builder().id("local-test").build();
        var config = SoeService.defaultConfigDto();
        List<String> cities = List.of("样例未知城市");
        assertThrows(IllegalArgumentException.class,
                () -> new IguopinSoeCollector(http).collect(source, config, cities, List.of(), () -> false));
        assertThrows(IllegalArgumentException.class,
                () -> new Ncss24365SoeCollector(http).collect(source, config, cities, List.of(), () -> false));
        verifyNoInteractions(http);
    }

    @Test
    void noticesKeepImageTitlesAndExcludeUnselectedRecruitmentTypes() throws Exception {
        String html = """
                <a title="示例物业服务有限公司实习生招聘公告" href="intern.html"><img alt=""></a>
                <a href="campus.html">示例单位 2027 届校园招聘公告</a>
                <a href="social.html">示例单位社会招聘公告</a>
                """;
        URI uri = URI.create("https://example.test/list.html");
        var http = mock(HttpClient.class);
        var config = SoeService.defaultConfigDto();
        config.setRecruitmentTypes(List.of(SoeModels.RECRUIT_INTERN, SoeModels.RECRUIT_SOCIAL));
        var source = SourceItemView.builder().engine(SoeModels.ENGINE_HTML_NOTICE).listUrl(uri.toString()).id("html").build();
        var response = response(200, html, uri, null);
        try (var transport = mockStatic(SoeSourceValidator.class)) {
            transport.when(() -> SoeSourceValidator.validatePublicHttpUrl(uri.toString(), false)).thenReturn(uri);
            transport.when(() -> SoeSourceValidator.sendPublic(eq(http), any(HttpRequest.class))).thenReturn(response);
            var items = new HtmlNoticeAndRssCollector(http).collect(source, config, List.of(), List.of(), () -> false);
            assertEquals(List.of(SoeModels.RECRUIT_INTERN, SoeModels.RECRUIT_SOCIAL),
                    items.stream().map(CollectedSoeItem::getRecruitmentType).toList());
        }
        assertFalse(HtmlNoticeAndRssCollector.isValidRecruitmentNoticeTitle("示例单位物业服务采购招标公告"));
    }

    @Test
    void dayeeBusinessErrorIsDifferentFromARealEmptyPage() throws Exception {
        assertThrows(IllegalStateException.class, () -> DayeeWecruitSoeCollector.parsePositionList(
                "{\"code\":500,\"data\":{\"pageData\":[]}}", "unused", null, null));
        assertTrue(DayeeWecruitSoeCollector.parsePositionList(
                "{\"code\":0,\"data\":{\"totalCount\":0,\"pageData\":[]}}", "unused", null, null).isEmpty());
    }

    @Test
    void recruitmentTypeAppliesToNcssAndRss() throws Exception {
        var ncss = mock(HttpClient.class);
        var rss = mock(HttpClient.class);
        URI rssUrl = URI.create("https://example.test/rss");
        var config = SoeService.defaultConfigDto();
        config.setRecruitmentTypes(List.of(SoeModels.RECRUIT_SOCIAL));
        var ncssResult = jsonResponse(Map.of("flag", true, "data", Map.of("list", List.of(
                Map.of("jobId", "campus", "jobName", "示例校园招聘", "recName", "示例国企", "recProperty", "国有企业"),
                Map.of("jobId", "social", "jobName", "示例社会招聘", "recName", "示例国企", "recProperty", "国有企业",
                        "recruitType", "2")))));
        var rssResult = response(200, """
                <rss><channel>
                  <item><title>示例校园招聘公告</title><link>https://example.test/campus</link></item>
                  <item><title>示例社会招聘公告</title><link>https://example.test/social</link></item>
                </channel></rss>
                """, rssUrl, null);
        try (var transport = mockStatic(SoeSourceValidator.class)) {
            transport.when(() -> SoeSourceValidator.validatePublicHttpUrl(rssUrl.toString(), false)).thenReturn(rssUrl);
            transport.when(() -> SoeSourceValidator.sendPublic(eq(ncss), any(HttpRequest.class))).thenReturn(ncssResult);
            transport.when(() -> SoeSourceValidator.sendPublic(eq(rss), any(HttpRequest.class))).thenReturn(rssResult);
            var ncssJobs = new Ncss24365SoeCollector(ncss).collect(SourceItemView.builder().id("ncss").build(),
                    config, List.of("南宁"), List.of(), () -> false);
            var rssJobs = new HtmlNoticeAndRssCollector(rss).collect(SourceItemView.builder().id("rss")
                    .engine(SoeModels.ENGINE_RSS_FEED).listUrl(rssUrl.toString()).build(), config, List.of(), List.of(), () -> false);
            assertEquals(List.of("ncss:social"), ncssJobs.stream().map(CollectedSoeItem::getJobKey).toList());
            assertEquals(List.of("示例社会招聘公告"), rssJobs.stream().map(CollectedSoeItem::getJobName).toList());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void redirectLimitAndValidationAreAppliedBeforeSendingTheNextRequest() throws Exception {
        URI uri = URI.create("https://192.0.2.10/feed");
        HttpClient http = mock(HttpClient.class);
        var request = HttpRequest.newBuilder(uri).GET().build();
        var redirect = response(302, "", uri, "/next");
        var success = response(200, "feed", uri.resolve("/next"), null);
        when(http.send(any(HttpRequest.class), ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenReturn(redirect, success);
        assertEquals("feed", SoeSourceValidator.sendPublic(http, request).body());
        verify(http).send(argThat(req -> req.uri().equals(uri.resolve("/next"))), any());

        reset(http);
        when(http.send(any(HttpRequest.class), ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenReturn(redirect);
        assertThrows(IOException.class, () -> SoeSourceValidator.sendPublic(http, request));
        verify(http, times(6)).send(any(HttpRequest.class), any());

        reset(http);
        var invalidRedirect = response(302, "", uri, "mailto:jobs@example.test");
        when(http.send(any(HttpRequest.class), ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenReturn(invalidRedirect);
        assertThrows(IllegalArgumentException.class, () -> SoeSourceValidator.sendPublic(http, request));
        verify(http).send(any(HttpRequest.class), any());
    }

    @Test
    void directoryRejectsMismatchedOrInsecureOfficialPortal() {
        var catalog = new SoeSourceCatalogService(null, mock(com.zeqi.application.soe.mapper.SoeCatalogOverrideMapper.class));
        String content = """
                {"catalogVersion":"test", "sources":[{"id":"ig","engine":"IGUOPIN"}],
                 "officialPortals":[{"id":"one","name":"示例","officialDomain":"official.example.test","url":"%s"}]}
                """;
        assertThrows(IllegalArgumentException.class, () -> catalog.saveValidatedCatalogOverride(
                content.formatted("https://other.example.test/recruit"), "test"));
        assertThrows(IllegalArgumentException.class, () -> catalog.saveValidatedCatalogOverride(
                content.formatted("http://official.example.test/recruit"), "test"));
        assertDoesNotThrow(() -> catalog.saveValidatedCatalogOverride(
                content.formatted("https://hire.official.example.test/recruit"), "test"));

        String govContent = """
                {"catalogVersion":"test", "sources":[{"id":"ig","engine":"IGUOPIN"}],
                 "officialPortals":[{"id":"gov","name":"政务示例","officialDomain":"job.mohrss.gov.cn","url":"%s"}]}
                """;
        assertDoesNotThrow(() -> catalog.saveValidatedCatalogOverride(
                govContent.formatted("http://job.mohrss.gov.cn/"), "test"));
        assertThrows(IllegalArgumentException.class, () -> catalog.saveValidatedCatalogOverride(
                govContent.formatted("http://job.mohrss.gov.cn.evil.test/"), "test"));
    }

    @Test
    void builtinCatalogPassesRemoteOverrideValidation() throws Exception {
        var catalog = new SoeSourceCatalogService(null, mock(com.zeqi.application.soe.mapper.SoeCatalogOverrideMapper.class));
        var builtin = catalog.loadBuiltinCatalog();
        String rawJson;
        try (var is = new org.springframework.core.io.ClassPathResource(SoeSourceCatalogService.BUILTIN_CATALOG_PATH).getInputStream()) {
            rawJson = new String(is.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        Map<String, Object> summary = assertDoesNotThrow(() -> catalog.saveValidatedCatalogOverride(rawJson, "builtin-self-check"));
        assertEquals(builtin.getSources().size(), summary.get("sourceCount"));
        assertEquals(builtin.getOfficialPortals().size(), summary.get("portalCount"));
    }

    private HttpResponse<String> jsonResponse(Object body) throws Exception {
        return response(200, json.writeValueAsString(body), null, null);
    }

    @SuppressWarnings("unchecked")
    private static HttpResponse<String> response(int status, String body, URI uri, String location) {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        when(response.uri()).thenReturn(uri);
        when(response.headers()).thenReturn(HttpHeaders.of(
                location == null ? Map.of() : Map.of("Location", List.of(location)), (key, value) -> true));
        return response;
    }
}
