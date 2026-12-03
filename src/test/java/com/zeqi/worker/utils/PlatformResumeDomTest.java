package com.zeqi.worker.utils;

import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Playwright;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "BOSS_TEST_CHROME", matches = ".+")
class PlatformResumeDomTest {
    @Test
    void skipsEmptyFirstCandidateAndKeepsVisibleResumeLines() {
        try (var playwright = Playwright.create(new Playwright.CreateOptions()
                    .setEnv(java.util.Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
             var browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                    .setHeadless(true).setExecutablePath(Path.of(System.getenv("BOSS_TEST_CHROME"))));
             var page = browser.newPage()) {
            page.setContent("""
                    <div id="shell"><h2>工作经历</h2><footer>无关页脚内容。无关页脚内容。无关页脚内容。无关页脚内容。无关页脚内容。</footer></div>
                    <main>
                      <h2>工作经历</h2>
                      <p>负责企业采购平台的需求梳理与数据分析，日常管理供应商资质。<br>参与审批流程重构并协调技术团队交付。</p>
                      <div class="resume-popup">忽略这个弹窗</div>
                      <section><h2>教育经历</h2><p>毕业于示例大学，完成供应链管理本科学位。</p></section>
                    </main>
                    """);
            String text = PlatformWebReadUtils.extractResumeDomText(page, List.of("#shell", "main"), "在线简历");
            assertNotNull(text);
            assertTrue(text.contains("负责企业采购"));
            assertTrue(text.contains("供应商资质。\n参与审批"));
            assertTrue(text.contains("协调技术团队交付。\n毕业于示例大学"));
            assertFalse(text.contains("无关页脚"));
            assertFalse(text.contains("忽略这个弹窗"));
        }
    }
}
