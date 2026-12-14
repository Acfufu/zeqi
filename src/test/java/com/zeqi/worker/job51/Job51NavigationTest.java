package com.zeqi.worker.job51;

import com.zeqi.application.entity.Job51Entity;
import com.zeqi.application.service.Job51Service;
import java.util.concurrent.atomic.AtomicReference;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Route;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named = "BOSS_TEST_CHROME", matches = ".+")
class Job51NavigationTest {
    @Test
    void applicationRedirectRequiresExactHistoryRowAndNeverResubmits() {
        try (var driver = Playwright.create(new Playwright.CreateOptions()
                .setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
             var browser = driver.chromium().launch(new BrowserType.LaunchOptions()
                     .setExecutablePath(Path.of(System.getenv("BOSS_TEST_CHROME"))).setHeadless(true));
             var context = browser.newContext()) {
            var job = new Job51Entity();
            job.setJobId(123456789L);
            job.setJobLink("https://jobs.51job.com/test/123456789.html");
            job.setDeliveryStatus("未投递");
            String resultUrl = "https://jobs.51job.com/applysuccess.php";
            String row = "<div class='apox'><div class='e'><a href='" + job.getJobLink() + "'>测试岗</a></div></div>";
            var history = new AtomicReference<>(row);
            var historyTarget = new AtomicReference<>("https://i.51job.com/userset/my_apply.php?type=sh&lang=c");
            var clicks = new java.util.concurrent.atomic.AtomicInteger();
            var reads = new java.util.concurrent.atomic.AtomicInteger();
            context.route("**/*", route -> {
                String url = route.request().url();
                String html;
                if (url.equals(job.getJobLink())) {
                    html = "<div class='tHeader'><div class='op'><button class='apply-btn-new' "
                            + "onclick=\"location.href='/applysuccess.php'\">申请职位</button></div></div>";
                } else if (url.equals(resultUrl)) {
                    clicks.incrementAndGet();
                    html = "<a href='https://login.51job.com/'>登录</a><div role=dialog>申请成功</div>";
                } else if (url.equals(Job51ApplicationPages.HISTORY_URL)) {
                    reads.incrementAndGet();
                    if (!historyTarget.get().equals(url)) {
                        route.fulfill(new Route.FulfillOptions().setStatus(302).setHeaders(Map.of("Location", historyTarget.get())));
                        return;
                    }
                    html = history.get();
                } else if (url.equals("https://login.51job.com/login.php")) {
                    html = "<form action='/login'>登录</form>";
                } else {
                    route.abort();
                    return;
                }
                route.fulfill(new Route.FulfillOptions().setContentType("text/html; charset=utf-8").setBody(html));
            });
            var page = context.newPage();
            var service = mock(Job51Service.class);
            var worker = new Job51(service);
            worker.setPage(page);
            worker.setConfig(new Job51Config());
            var result = worker.deliverSingleJob(job);
            assertTrue(result.success(), result.message());
            assertEquals("已投递", result.deliveryStatus());
            assertTrue(result.alreadyApplied(), "历史记录不能证明本次才投递，不能重复记入今日额度");
            assertEquals(resultUrl, page.url());
            assertEquals(1, context.pages().size());
            history.set(row.replace("123456789", "1234567890") + "<aside class='recommend'>" + row + "</aside>"
                    + "<div hidden>" + row + "</div>" + row.replace("jobs.51job.com", "jobs.51job.com.example.org"));
            assertEquals("待核对", worker.deliverSingleJob(job).deliveryStatus());
            historyTarget.set("https://login.51job.com/login.php");
            var expired = worker.deliverSingleJob(job);
            assertTrue(expired.block().loginExpired());
            assertEquals("待核对", expired.deliveryStatus());
            historyTarget.set(Job51ApplicationPages.HISTORY_URL);
            history.set("<div class='captcha-modal'>请完成验证</div>" + row);
            assertTrue(worker.deliverSingleJob(job).block().riskPaused());
            assertEquals(4, clicks.get());
            assertEquals(4, reads.get());
            assertEquals(1, context.pages().size());
            verify(service).syncAlreadyDelivered(job.getJobId());
            verify(service, never()).markDelivered(anyLong());
        }
    }

    @Test
    void changedDocumentsCannotConfirmTheOriginalJobAndCampusIsSkipped() {
        try (var driver = Playwright.create(new Playwright.CreateOptions()
                .setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
             var browser = driver.chromium().launch(new BrowserType.LaunchOptions()
                     .setExecutablePath(Path.of(System.getenv("BOSS_TEST_CHROME"))).setHeadless(true));
             var page = browser.newPage()) {
            var service = mock(Job51Service.class);
            var worker = new Job51(service);
            var job = new Job51Entity();
            job.setJobId(123456789L);
            job.setJobLink("https://jobs.51job.com/test/123456789.html");
            job.setDeliveryStatus("未投递");
            var action = new AtomicReference<>("location.href='/test/987654321.html'");
            page.route("**/*", route -> {
                String url = route.request().url();
                if (!url.endsWith(".html")) {
                    route.abort();
                    return;
                }
                String button = url.equals(job.getJobLink())
                        ? "<button class='apply-btn-new' onclick=\"" + action.get() + "\">申请职位</button>"
                        : "<button class='apply-btn-new'>已申请</button>";
                route.fulfill(new Route.FulfillOptions().setContentType("text/html; charset=utf-8")
                        .setBody("<div class='tHeader'><div class='op'>" + button + "</div></div>"));
            });
            worker.setPage(page);
            worker.setConfig(new Job51Config());
            assertEquals("待核对", worker.deliverSingleJob(job).deliveryStatus());
            action.set("location.reload()");
            assertEquals("待核对", worker.deliverSingleJob(job).deliveryStatus());
            action.set("document.body.innerHTML='<div role=dialog>当前投递的是校招网申职位，需前往应届生求职平台进行申请</div>'");
            assertTrue(worker.deliverSingleJob(job).skipped());
            verify(service, never()).markDelivered(anyLong());
            action.set("this.innerText='已投递'");
            assertTrue(worker.deliverSingleJob(job).success());
            verify(service).markDelivered(job.getJobId());
        }
    }
}
