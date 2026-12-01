package com.zeqi.application.util;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.util.Locale;
import java.util.regex.Pattern;
import javax.net.ssl.SSLHandshakeException;

/**
 * 面向普通求职者的统一异常消息转译工具：
 * <ul>
 *     <li>将 Playwright / Patchright 驱动堆栈、浏览器关闭、网络/代理/超时、SQLite 忙锁等底层技术错误转译为人话；</li>
 *     <li>严禁把 JS/Java 堆栈、核心类名或本机绝对磁盘路径暴露到前端提示中（详细异常由调用方写入日志）；</li>
 *     <li>保留业务层主动抛出的简洁中文提示（如参数校验、额度拦截、AI Key 未配置等）。</li>
 * </ul>
 */
public final class UserFriendlyErrorTranslator {

    private static final Pattern HAN_PATTERN = Pattern.compile("\\p{IsHan}");
    private static final Pattern BROWSER_CRASH_PATTERN = Pattern.compile("\\b(?:crash|crashed|oom|sigkill|sigsegv)\\b");
    private static final Pattern NONZERO_BROWSER_EXIT = Pattern.compile("\\bexitcode=-?[1-9]\\d*\\b");
    private static final Pattern TECHNICAL_LEAK_PATTERN = Pattern.compile(
            "(?i)(Error\\s*\\{|stack\\s*=|name\\s*=\\s*'|TargetClosedError|PlaywrightException|"
                    + "DispatcherConnection|coreBundle\\.js|node:internal|java\\.|org\\.|com\\.|"
                    + "Exception:|\\bat\\s+[\\w.$]+\\(|[A-Za-z]:\\\\|/Users/|/home/|\\.(js|java|ts):\\d+)"
    );

    private UserFriendlyErrorTranslator() {
    }

    /**
     * 判断异常链是否由用户手动关闭采集浏览器窗口或标签页触发。
     */
    public static boolean isBrowserClosed(Throwable throwable) {
        return isBrowserClosureMessage(collectMessagesLower(throwable));
    }

    public static boolean isBrowserFatalError(Throwable throwable) {
        String message = collectMessagesLower(throwable);
        return isBrowserClosureMessage(message) || isBrowserCrashMessage(message);
    }

    private static boolean isBrowserCrashMessage(String message) {
        return BROWSER_CRASH_PATTERN.matcher(message).find() || NONZERO_BROWSER_EXIT.matcher(message).find();
    }

    private static boolean isBrowserClosureMessage(String combined) {
        if (isBrowserCrashMessage(combined)
                || combined.contains("failed to launch")
                || combined.contains("executable doesn't exist")
                || combined.contains("exit code")) {
            return false;
        }
        return combined.contains("targetclosederror")
                || combined.contains("target page, context or browser has been closed")
                || combined.contains("browser has been closed")
                || combined.contains("context has been closed")
                || combined.contains("page has been closed")
                || combined.contains("target closed")
                || combined.contains("page closed")
                || combined.contains("已关闭采集浏览器窗口");
    }

    /**
     * 登录/唤起受控浏览器场景专用转译。
     */
    public static String translateLoginError(Throwable throwable, String platformLabel) {
        if (isBrowserClosed(throwable)) {
            return "已关闭采集浏览器窗口，本次登录已取消；需要时可随时重新点击登录。";
        }
        String label = (platformLabel == null || platformLabel.isBlank()) ? "招聘平台" : platformLabel.trim();
        return translate(throwable, "打开" + label + "登录页失败");
    }

    /**
     * 通用面向用户的异常转译。
     *
     * @param throwable      捕获的异常
     * @param fallbackAction 兜底操作描述（例如「启动猎聘任务失败」「保存配置失败」）
     */
    public static String translate(Throwable throwable, String fallbackAction) {
        String prefix = normalizeFallback(fallbackAction);
        if (throwable == null) {
            return prefix + "，请稍后重试。";
        }

        String combinedLower = collectMessagesLower(throwable);
        if (isBrowserClosureMessage(combinedLower)) {
            return "采集浏览器窗口已关闭，当前操作已中断；如需继续请重新点击启动。";
        }
        if (isBrowserCrashMessage(combinedLower)) {
            return "采集浏览器异常崩溃，请稍后重试。";
        }

        if (combinedLower.contains("executable doesn't exist")
                || combinedLower.contains("未找到可用的浏览器")) {
            return "未检测到可用的 Chrome 或 Edge 浏览器，请安装其中一款后重试。也可通过环境变量指定浏览器路径。";
        }
        if (combinedLower.contains("user data directory is already in use")
                || combinedLower.contains("processsingleton")
                || combinedLower.contains("singletonlock")) {
            return "采集浏览器窗口正被其他进程占用，请先关闭已打开的受控浏览器后重试。";
        }
        if (combinedLower.contains("patchright-driver") && combinedLower.contains("cannot find")) {
            return "浏览器运行组件未就绪，请确认软件目录完整后重启再试。";
        }
        if (combinedLower.contains("err_proxy_connection_failed")
                || combinedLower.contains("err_tunnel_connection_failed")
                || combinedLower.contains("err_socks_connection_failed")) {
            return "代理连接异常，请检查代理软件状态，或将国内招聘网站设为直连后重试。";
        }
        if (hasCause(throwable, UnknownHostException.class, ConnectException.class, NoRouteToHostException.class)
                || combinedLower.contains("err_name_not_resolved")
                || combinedLower.contains("err_internet_disconnected")
                || combinedLower.contains("err_connection_refused")
                || combinedLower.contains("err_connection_reset")
                || combinedLower.contains("err_connection_closed")
                || combinedLower.contains("err_network_changed")) {
            return "无法连接目标网站，请检查网络连接（如开启了代理，建议将国内招聘网站设为直连）后重试。";
        }
        if (hasCause(throwable, SocketTimeoutException.class, HttpTimeoutException.class)
                || combinedLower.contains("timeouterror")
                || combinedLower.contains("err_timed_out")
                || (combinedLower.contains("timeout") && combinedLower.contains("exceeded"))) {
            return "页面加载或网络响应超时，请稍后重试（如开启了代理，建议将招聘网站设为直连）。";
        }
        if (combinedLower.contains("err_aborted")
                || combinedLower.contains("execution context was destroyed")
                || combinedLower.contains("frame was detached")
                || combinedLower.contains("navigation interrupted")) {
            return "页面发生跳转或中断，请稍后重试。";
        }
        if (hasCause(throwable, SSLHandshakeException.class)
                || combinedLower.contains("err_cert_")
                || combinedLower.contains("pkix path")) {
            return "安全连接校验失败，请检查系统时间或网络代理设置后重试。";
        }
        if (combinedLower.contains("sqlite_busy")
                || combinedLower.contains("database is locked")
                || combinedLower.contains("sqlite_locked")) {
            return "本地数据库正忙，请稍候 1~2 秒后重试。";
        }
        if (combinedLower.contains("incorrect api key")
                || combinedLower.contains("invalid api key")
                || combinedLower.contains("invalid_api_key")) {
            return "AI 接口密钥无效，请前往「设置 → AI 与背调」核对 API Key。";
        }
        if (combinedLower.contains("insufficient_quota")
                || combinedLower.contains("rate_limit_exceeded")
                || combinedLower.contains("too many requests")) {
            return "AI 接口请求过于频繁或额度不足，请稍后重试或检查服务商账户余额。";
        }

        // 若是业务层主动抛出的干净中文提示，直接保留展示
        String cleanBusiness = findSafeBusinessMessage(throwable);
        if (cleanBusiness != null) {
            return cleanBusiness;
        }

        return prefix + "，请稍后重试（详细日志可在数据目录 logs 中查看）。";
    }

    /**
     * 判断一条原始消息是否已经是对普通用户安全可读的简短中文文案。
     */
    public static boolean isSafeUserMessage(String raw) {
        if (raw == null) return false;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > 140) return false;
        if (trimmed.indexOf('\n') >= 0 || trimmed.indexOf('\r') >= 0) return false;
        if (!HAN_PATTERN.matcher(trimmed).find()) return false;
        return !TECHNICAL_LEAK_PATTERN.matcher(trimmed).find();
    }

    private static String findSafeBusinessMessage(Throwable throwable) {
        Throwable cursor = throwable;
        int depth = 0;
        while (cursor != null && depth++ < 8) {
            String msg = cursor.getMessage();
            if (isSafeUserMessage(msg)) {
                return msg.trim();
            }
            cursor = cursor.getCause();
        }
        return null;
    }

    private static String collectMessagesLower(Throwable throwable) {
        StringBuilder sb = new StringBuilder();
        Throwable cursor = throwable;
        int depth = 0;
        while (cursor != null && depth++ < 8) {
            sb.append(' ').append(cursor.getClass().getSimpleName());
            if (cursor.getMessage() != null) {
                sb.append(' ').append(cursor.getMessage());
            }
            cursor = cursor.getCause();
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    @SafeVarargs
    private static boolean hasCause(Throwable throwable, Class<? extends Throwable>... types) {
        Throwable cursor = throwable;
        int depth = 0;
        while (cursor != null && depth++ < 8) {
            for (Class<? extends Throwable> type : types) {
                if (type.isInstance(cursor)) {
                    return true;
                }
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    private static String normalizeFallback(String fallbackAction) {
        if (fallbackAction == null || fallbackAction.isBlank()) {
            return "操作暂时未能完成";
        }
        String s = fallbackAction.trim();
        while (s.endsWith(":") || s.endsWith("：") || s.endsWith("。") || s.endsWith(".")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        return s.isEmpty() ? "操作暂时未能完成" : s;
    }
}
