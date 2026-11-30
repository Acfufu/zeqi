package com.zeqi.application.notification.channel;

import com.zeqi.application.notification.dto.NotificationModels;
import com.zeqi.application.notification.dto.NotificationModels.NotificationMessage;
import com.zeqi.application.notification.dto.NotificationModels.SendResult;
import jakarta.mail.internet.MimeMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.*;

import static com.zeqi.application.notification.channel.HttpNotificationSupport.*;

/**
 * 个人邮箱 SMTP 推送通道（支持 QQ / 网易 163 / Gmail 及自定义 SMTP，支持 HTML 图文简报）。
 */
@Component
public class EmailSmtpChannelSender implements NotificationChannelSender {

    @Override
    public String channelType() {
        return NotificationModels.TYPE_EMAIL_SMTP;
    }

    @Override
    public String displayName() {
        return "个人邮箱 (SMTP)";
    }

    @Override
    public Set<String> secretFieldNames() {
        return Set.of("password");
    }

    @Override
    public String validateConfig(Map<String, Object> config) {
        String host = str(config, "host");
        int port = intVal(config, "port", 465);
        String username = str(config, "username");
        String password = str(config, "password");
        String toAddress = str(config, "toAddress");
        if (host.isEmpty()) return "请填写 SMTP 服务器地址（如 smtp.qq.com）";
        if (port <= 0 || port > 65535) return "SMTP 端口无效（通常为 465 或 587）";
        if (!Set.of("SSL", "STARTTLS", "NONE").contains(resolveSecurity(config))) return "SMTP 加密方式无效";
        if (username.isEmpty() || !username.contains("@")) return "请填写有效的发件人邮箱地址";
        if (password.isEmpty()) return "请填写邮箱授权码或应用专用密码";
        if (!toAddress.isEmpty()) {
            for (String addr : splitRecipients(toAddress)) {
                if (!addr.contains("@")) return "收件人邮箱格式无效";
            }
        }
        return null;
    }

    @Override
    public SendResult send(Map<String, Object> config, NotificationMessage message, boolean stealthMode) {
        String err = validateConfig(config);
        if (err != null) return SendResult.fail(err);

        String host = str(config, "host");
        int port = intVal(config, "port", 465);
        String username = str(config, "username");
        String password = str(config, "password");
        String fromName = str(config, "fromName");
        if (fromName.isEmpty()) fromName = stealthMode ? "ZeQi 提醒" : "择栖 ZeQi 求职参谋";
        String rawTo = str(config, "toAddress");
        List<String> recipients = rawTo.isEmpty() ? List.of(username) : splitRecipients(rawTo);
        String security = resolveSecurity(config);

        try {
            JavaMailSenderImpl sender = buildMailSender(host, port, username, password, security);
            MimeMessage mime = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mime, true, StandardCharsets.UTF_8.name());
            helper.setFrom(username, fromName);
            helper.setTo(recipients.toArray(String[]::new));
            String subject = message.effectiveTitle(stealthMode);
            helper.setSubject(subject);

            String plain = message.effectivePlainText(stealthMode);
            String html = message.effectiveHtml(stealthMode);
            if (html == null || html.isBlank()) {
                html = renderSimpleEmailHtml(subject, message.effectiveMarkdown(stealthMode));
            }
            helper.setText(plain, html);
            sender.send(mime);
            return SendResult.ok("邮件已发送至 " + String.join(", ", recipients));
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            if (msg.contains("535") || msg.toLowerCase(Locale.ROOT).contains("authentication")) {
                return SendResult.fail("SMTP 鉴权失败（535）：请确认填写的是邮箱「授权码/应用专用密码」而非登录密码");
            }
            return SendResult.fail("邮件发送失败，请检查 SMTP 地址、加密方式和邮箱配置");
        }
    }

    public static String resolveSecurity(Map<String, Object> config) {
        String security = str(config, "security").toUpperCase(Locale.ROOT);
        return security.isEmpty() ? (intVal(config, "port", 465) == 465 ? "SSL" : "STARTTLS") : security;
    }

    static JavaMailSenderImpl buildMailSender(String host, int port, String username, String password, String security) {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(host);
        sender.setPort(port);
        sender.setUsername(username);
        sender.setPassword(password);
        sender.setDefaultEncoding(StandardCharsets.UTF_8.name());

        Properties props = sender.getJavaMailProperties();
        props.put("mail.transport.protocol", "smtp");
        props.put("mail.smtp.auth", "true");
        props.put("mail.smtp.connectiontimeout", "10000");
        props.put("mail.smtp.timeout", "12000");
        props.put("mail.smtp.writetimeout", "10000");
        props.put("mail.smtp.ssl.checkserveridentity", "true");
        if ("SSL".equalsIgnoreCase(security)) {
            props.put("mail.smtp.ssl.enable", "true");
            props.put("mail.smtp.starttls.enable", "false");
        } else if ("STARTTLS".equalsIgnoreCase(security)) {
            props.put("mail.smtp.ssl.enable", "false");
            props.put("mail.smtp.starttls.enable", "true");
            props.put("mail.smtp.starttls.required", "true");
        } else {
            props.put("mail.smtp.ssl.enable", "false");
            props.put("mail.smtp.starttls.enable", "false");
        }
        return sender;
    }

    public static List<String> splitRecipients(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        List<String> list = new ArrayList<>();
        for (String part : raw.split("[,;，；\\s]+")) {
            String s = part.trim();
            if (!s.isEmpty()) list.add(s);
        }
        return list;
    }

    public static String renderSimpleEmailHtml(String title, String markdown) {
        StringBuilder body = new StringBuilder();
        String[] lines = (markdown == null ? "" : markdown).split("\\r?\\n");
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty()) {
                body.append("<div style=\"height:8px\"></div>");
            } else if (line.startsWith("### ")) {
                body.append("<h3 style=\"margin:14px 0 6px;font-size:14px;color:#165e5a;\">")
                        .append(formatInlineHtml(line.substring(4))).append("</h3>");
            } else if (line.startsWith("## ")) {
                body.append("<h2 style=\"margin:0 0 10px;font-size:16px;color:#123634;\">")
                        .append(formatInlineHtml(line.substring(3))).append("</h2>");
            } else if (line.startsWith("> ")) {
                body.append("<div style=\"margin:4px 0;padding:6px 10px;border-left:3px solid #196b67;background:#f3f7f4;color:#465a54;font-size:13px;\">")
                        .append(formatInlineHtml(line.substring(2))).append("</div>");
            } else {
                body.append("<div style=\"margin:4px 0;font-size:13.5px;line-height:1.65;color:#1d2926;\">")
                        .append(formatInlineHtml(line)).append("</div>");
            }
        }
        return """
                <!DOCTYPE html>
                <html lang="zh-CN">
                <body style="margin:0;padding:20px;background:#eef3f0;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI','PingFang SC','Microsoft YaHei',sans-serif;">
                  <div style="max-width:640px;margin:0 auto;background:#fdfdfb;border:1px solid #d2ddd5;border-radius:14px;overflow:hidden;">
                    <div style="background:#196b67;color:#ffffff;padding:16px 20px;">
                      <div style="font-size:16px;font-weight:600;">%s</div>
                    </div>
                    <div style="padding:18px 20px;">%s</div>
                    <div style="padding:12px 20px;border-top:1px solid #e4ece6;background:#f6f9f6;color:#5b6e68;font-size:12px;">
                      由本机「择栖 ZeQi」发出 · 数据仅留存于您的本地设备
                    </div>
                  </div>
                </body>
                </html>
                """.formatted(escapeHtml(title), body.toString());
    }

    private static String formatInlineHtml(String text) {
        String escaped = escapeHtml(text);
        // 转换 [文本](https://...) 为安全链接
        escaped = escaped.replaceAll("\\[([^\\]]+)\\]\\((https?://[^)\\s]+)\\)",
                "<a href=\"$2\" style=\"color:#196b67;text-decoration:none;font-weight:600;\">$1</a>");
        // **加粗**
        escaped = escaped.replaceAll("\\*\\*([^*]+)\\*\\*", "<strong>$1</strong>");
        // `代码/标签`
        escaped = escaped.replaceAll("`([^`]+)`",
                "<span style=\"display:inline-block;padding:1px 6px;border-radius:4px;background:#e9f0ec;color:#165e5a;font-size:12px;font-weight:600;\">$1</span>");
        return escaped;
    }
}
