package com.zeqi.worker.boss;

import com.microsoft.playwright.Page;
import com.zeqi.application.scoring.dto.PlatformExpectationModels.ExpectationDetectionResult;
import com.zeqi.application.scoring.dto.PlatformExpectationModels.FavoriteListFetchResult;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static com.zeqi.application.scoring.dto.PlatformExpectationModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BossPlatformFeedProviderTest {

    private final BossPlatformFeedProvider provider = new BossPlatformFeedProvider(null);

    @Test
    void onlyExplicitSuccessfulEmptyExpectationArrayCanRemoveExistingExpectations() {
        for (String invalid : new String[]{
                "{}",
                "{\"code\": 8, \"zpData\": {\"expectList\": []}}",
                "{\"code\": \"error\", \"zpData\": {\"expectList\": []}}",
                "{\"code\": 0, \"zpData\": {\"expectList\": [{}]}}",
                "{\"code\": 0, \"zpData\": {\"jobList\": []}}"
        }) {
            assertEquals(STATUS_ERROR, detect(invalid).status(), invalid);
        }
        var empty = detect("{\"code\": 0, \"zpData\": {\"expectList\": []}}");
        assertEquals(STATUS_EMPTY, empty.status());
        assertTrue(empty.expectations().isEmpty());
    }

    @Test
    void favoritePaginationStopsAtThreePagesAndPreservesDistinctRecruiterKeys() {
        Page page = readyPage();
        when(page.evaluate(anyString(), contains("page=1&"))).thenReturn(favoritePage("same", "a", true));
        when(page.evaluate(anyString(), contains("page=2&"))).thenReturn(favoritePage("same", "b", true));
        when(page.evaluate(anyString(), contains("page=3&"))).thenReturn(favoritePage("other", "c", true));

        var result = fetch(page);
        assertEquals(STATUS_SUCCESS, result.status());
        assertTrue(result.truncated());
        assertFalse(result.confirmedApiOk());
        assertEquals(3, result.items().size());
        verify(page, never()).evaluate(anyString(), contains("page=4&"));
    }

    @Test
    void onlyCompleteFavoriteApiPaginationCanConfirmAbsence() {
        Page page = readyPage();
        when(page.evaluate(anyString(), contains("page=1&"))).thenReturn(favoritePage("first", "a", true));
        when(page.evaluate(anyString(), contains("page=2&"))).thenReturn("{}");
        var partial = fetch(page);
        assertTrue(partial.truncated());
        assertFalse(partial.confirmedApiOk());
        assertEquals(1, partial.items().size());

        when(page.evaluate(anyString(), contains("page=2&"))).thenReturn(favoritePage("second", "b", false));
        var complete = fetch(page);
        assertTrue(complete.confirmedApiOk());
        assertFalse(complete.truncated());
        assertEquals(2, complete.items().size());

        when(page.evaluate(anyString(), contains("page=1&"))).thenReturn(
                "{\"code\":0,\"zpData\":{\"cardList\":[]}}");
        assertFalse(fetch(page).confirmedApiOk());

        when(page.evaluate(anyString(), contains("page=1&"))).thenReturn(
                "{\"code\":0,\"zpData\":{\"cardList\":[],\"hasMore\":false}}");
        var empty = fetch(page);
        assertTrue(empty.confirmedApiOk());
        assertTrue(empty.items().isEmpty());
    }

    private ExpectationDetectionResult detect(String body) {
        Page page = readyPage();
        when(page.evaluate(anyString(), anyString())).thenReturn(body);
        return ReflectionTestUtils.invokeMethod(provider, "detectBossExpectationsInTab", page);
    }

    private FavoriteListFetchResult fetch(Page page) {
        return ReflectionTestUtils.invokeMethod(provider, "fetchBossFavoritesInTab", page);
    }

    private static Page readyPage() {
        Page page = mock(Page.class);
        when(page.url()).thenReturn("https://www.zhipin.com/web/geek/jobs");
        when(page.evaluate(anyString())).thenReturn(true);
        return page;
    }

    private static String favoritePage(String job, String recruiter, boolean more) {
        return """
                {"code":0,"zpData":{"hasMore":%s,"cardList":[{"encryptJobId":"%s","encryptBossId":"%s"}]}}
                """.formatted(more, job, recruiter);
    }
}
