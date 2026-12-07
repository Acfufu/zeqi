package com.zeqi.application.service;

import com.sun.net.httpserver.HttpServer;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class AiServiceBodyTimeoutTest {

    @Test
    void slowResponseBodyIsCancelledWithinTotalBudget() throws Exception {
        CountDownLatch headersSent = new CountDownLatch(1);
        CountDownLatch releaseServer = new CountDownLatch(1);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ExecutorService executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        server.createContext("/slow", exchange -> {
            byte[] part1 = "{\"partial\":".getBytes(StandardCharsets.UTF_8);
            byte[] part2 = "true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            // 立即发送 200 响应头与第一段正文，随后故意挂起正文传输
            exchange.sendResponseHeaders(200, part1.length + part2.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(part1);
                os.flush();
                headersSent.countDown();
                releaseServer.await(5, TimeUnit.SECONDS);
                os.write(part2);
                os.flush();
            } catch (Exception ignore) {
                // 客户端超时取消后连接断开属预期行为
            }
        });
        server.createContext("/fast", exchange -> {
            byte[] ok = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(ok);
            }
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            AiService ai = new AiService(mock(ConfigService.class), null);
            JSONObject payload = new JSONObject().put("model", "demo");

            // 1. 慢正文场景：响应头已立即返回，但正文超过 500ms 预算时必须强制超时取消，不得等满 5 秒
            long startMs = System.currentTimeMillis();
            assertThrows(HttpTimeoutException.class, () -> ai.sendRawJsonWithBudgetMs(
                    "http://127.0.0.1:" + port + "/slow", "sk-test", null, payload, 500L
            ));
            long elapsedMs = System.currentTimeMillis() - startMs;
            assertTrue(headersSent.await(2, TimeUnit.SECONDS), "服务端应已发出响应头");
            assertTrue(elapsedMs < 2_500L, "超时取消耗时不应等待慢正文结束，实际耗时=" + elapsedMs + "ms");

            // 2. 正常快速响应场景：在预算内完整读取响应正文
            HttpResponse<String> fast = ai.sendRawJsonWithBudgetMs(
                    "http://127.0.0.1:" + port + "/fast", "sk-test", null, payload, 2_000L
            );
            assertEquals(200, fast.statusCode());
            assertEquals("{\"ok\":true}", fast.body());
        } finally {
            releaseServer.countDown();
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
