package com.zeqi.application.util;

import org.junit.jupiter.api.Test;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class UserFriendlyErrorTranslatorTest {

    @Test
    void translatesPlaywrightTargetClosedStackWithoutLeakingPaths() {
        RuntimeException playwrightRaw = new RuntimeException(
                "Error { message='Target page, context or browser has been closed name='TargetClosedError "
                        + "stack='TargetClosedError: Target page, context or browser has been closed "
                        + "at DispatcherConnection.dispatch (C:\\mock-workspace\\zeqi\\build\\patchright-driver\\package\\lib\\coreBundle.js:71837:59)"
        );
        RuntimeException wrapped = new RuntimeException("打开猎聘登录页失败: " + playwrightRaw.getMessage(), playwrightRaw);

        assertTrue(UserFriendlyErrorTranslator.isBrowserClosed(wrapped));

        String loginMsg = UserFriendlyErrorTranslator.translateLoginError(wrapped, "猎聘");
        assertTrue(loginMsg.contains("已关闭采集浏览器窗口"));
        assertTrue(loginMsg.contains("取消"));
        assertFalse(loginMsg.contains("TargetClosedError"));
        assertFalse(loginMsg.contains("coreBundle.js"));
        assertFalse(loginMsg.contains("C:\\mock-workspace"));

        String taskMsg = UserFriendlyErrorTranslator.translate(wrapped, "启动猎聘任务失败");
        assertTrue(taskMsg.contains("采集浏览器窗口已关闭"));
        assertFalse(taskMsg.contains("DispatcherConnection"));
    }

    @Test
    void distinguishesBrowserCrashesAndLaunchFailuresFromCancellation() {
        for (String reason : List.of("Page crashed", "browser crash", "OOM", "SIGKILL", "SIGSEGV")) {
            var crash = new RuntimeException("打开浏览器失败", new RuntimeException("TargetClosedError: " + reason));
            assertFalse(UserFriendlyErrorTranslator.isBrowserClosed(crash), reason);
            assertEquals("采集浏览器异常崩溃，请稍后重试。", UserFriendlyErrorTranslator.translateLoginError(crash, "猎聘"));
        }

        for (String reason : List.of("Failed to launch", "exit code 1", "Executable doesn't exist",
                "process did exit: exitCode=1, signal=null")) {
            var launchFailure = new RuntimeException("TargetClosedError: " + reason);
            assertFalse(UserFriendlyErrorTranslator.isBrowserClosed(launchFailure), reason);
        }

        var noBrowser = new RuntimeException("TargetClosedError: Executable doesn't exist");
        String message = UserFriendlyErrorTranslator.translateLoginError(noBrowser, "猎聘");
        assertTrue(message.contains("请安装其中一款"));
        assertFalse(message.contains("设置"));

        var cleanExit = new RuntimeException("TargetClosedError: process did exit: exitCode=0, signal=null");
        assertTrue(UserFriendlyErrorTranslator.isBrowserClosed(cleanExit));
    }

    @Test
    void translatesTimeoutNetworkAndSqliteBusyIntoPlainChinese() {
        String timeoutMsg = UserFriendlyErrorTranslator.translate(
                new SocketTimeoutException("Read timed out"), "打开Boss登录页失败"
        );
        assertTrue(timeoutMsg.contains("超时"));
        assertFalse(timeoutMsg.contains("SocketTimeoutException"));

        String networkMsg = UserFriendlyErrorTranslator.translate(
                new ConnectException("Connection refused: 127.0.0.1:18080"), "启动智联任务失败"
        );
        assertTrue(networkMsg.contains("无法连接目标网站"));

        String busyMsg = UserFriendlyErrorTranslator.translate(
                new RuntimeException("[SQLITE_BUSY] The database file is locked (database is locked)"), "保存配置失败"
        );
        assertTrue(busyMsg.contains("本地数据库正忙"));
        assertFalse(busyMsg.contains("SQLITE_BUSY"));
    }

    @Test
    void preservesCleanBusinessMessagesAndMasksTechnicalLeaks() {
        String clean = UserFriendlyErrorTranslator.translate(
                new IllegalStateException("请先在「设置 → AI 与背调」配置有效的模型 API Key"), "提交 AI 分析失败"
        );
        assertEquals("请先在「设置 → AI 与背调」配置有效的模型 API Key", clean);

        String leak = UserFriendlyErrorTranslator.translate(
                new RuntimeException("保存失败: java.nio.file.AccessDeniedException: C:\\Users\\test\\secret.db"), "保存配置失败"
        );
        assertFalse(leak.contains("C:\\Users"));
        assertFalse(leak.contains("AccessDeniedException"));
        assertTrue(leak.startsWith("保存配置失败"));
    }
}
