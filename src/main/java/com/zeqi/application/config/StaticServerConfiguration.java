package com.zeqi.application.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.catalina.connector.Connector;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.stream.Stream;

/**
 * 静态资源额外端口配置。
 * 默认关闭（统一走 9527 主端口，避免无意暴露未绑回环地址的 6866 端口）；
 * 若显式启用 {@code zeqi.static-server.extra-port-enabled=true}，则按相同 {@code server.address} 绑定 6866。
 */
@Slf4j
@Configuration
@RequiredArgsConstructor
public class StaticServerConfiguration {
    private static final int FRONTEND_PORT = 6866;
    private static final String DIST_PATH = "src/main/resources/dist";
    private static final String STATIC_PATH = "src/main/resources/static";

    private final ZeQiRuntimeProperties runtimeProperties;

    @Value("${server.address:127.0.0.1}")
    private String serverAddress;

    @Bean
    public WebServerFactoryCustomizer<TomcatServletWebServerFactory> servletContainer() {
        return server -> {
            if (runtimeProperties == null
                    || runtimeProperties.getStaticServer() == null
                    || !runtimeProperties.getStaticServer().isExtraPortEnabled()) {
                log.debug("额外静态资源端口 {} 已关闭，静态页面统一由主服务端口提供", FRONTEND_PORT);
                return;
            }

            if (detectFrontendDevServer()) {
                log.info("检测到前端开发服务运行在端口 {}", FRONTEND_PORT);
                return;
            }

            if (checkStaticResources()) {
                log.info("已启用额外静态资源端口 {}:{}", serverAddress, FRONTEND_PORT);
                Connector connector = new Connector(TomcatServletWebServerFactory.DEFAULT_PROTOCOL);
                connector.setPort(FRONTEND_PORT);
                if (serverAddress != null && !serverAddress.isBlank()) {
                    connector.setProperty("address", serverAddress.trim());
                }
                server.addAdditionalTomcatConnectors(connector);
            } else {
                log.warn("未检测到前端开发服务，也未找到静态资源");
            }
        };
    }

    private boolean detectFrontendDevServer() {
        String[] hosts = {"127.0.0.1", "[::1]", "localhost"};

        for (String host : hosts) {
            try {
                String bareHost = host;
                if (bareHost.startsWith("[") && bareHost.endsWith("]")) {
                    bareHost = bareHost.substring(1, bareHost.length() - 1);
                }
                URI uri = new URI("http", null, bareHost, FRONTEND_PORT, "/", null, null);
                URL url = uri.toURL();
                HttpURLConnection connection = (HttpURLConnection) url.openConnection();

                connection.setRequestMethod("GET");
                connection.setConnectTimeout(1500);
                connection.setReadTimeout(1500);
                connection.setInstanceFollowRedirects(false);

                int responseCode = connection.getResponseCode();
                connection.disconnect();

                if (responseCode >= 200 && responseCode < 500) {
                    return true;
                }
            } catch (Exception e) {
                log.debug("检测前端服务失败 ({}): {}", host, e.getMessage());
            }
        }

        return false;
    }

    private boolean checkStaticResources() {
        boolean hasFsDist = hasContent(Paths.get(DIST_PATH));
        boolean hasFsStatic = hasContent(Paths.get(STATIC_PATH));
        boolean hasClasspathDist = new ClassPathResource("dist/index.html").exists();
        boolean hasClasspathStatic = new ClassPathResource("static/index.html").exists();
        return hasFsDist || hasFsStatic || hasClasspathDist || hasClasspathStatic;
    }

    private boolean hasContent(Path path) {
        if (!Files.isDirectory(path)) {
            return false;
        }
        try (Stream<Path> stream = Files.list(path)) {
            return stream.findAny().isPresent();
        } catch (IOException e) {
            log.debug("检查路径失败: {}", path, e);
            return false;
        }
    }
}
