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
