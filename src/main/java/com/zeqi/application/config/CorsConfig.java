package com.zeqi.application.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

import java.util.List;

/**
 * CORS跨域配置
 */
@Configuration
public class CorsConfig {

    public static final List<String> UPDATE_DEV_ORIGINS = List.of(
            "http://localhost:6866", "http://127.0.0.1:6866", "http://[::1]:6866");

    @Bean
    public CorsFilter corsFilter(ZeQiRuntimeProperties runtime) {
        CorsConfiguration config = new CorsConfiguration();

        // 允许所有域名跨域
        config.addAllowedOriginPattern("*");

        // 允许所有请求头
        config.addAllowedHeader("*");

        // 允许所有请求方法
        config.addAllowedMethod("*");

        // 允许携带凭证
        config.setAllowCredentials(true);

        // 预检请求的有效期，单位为秒
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        var update = new CorsConfiguration();
        if (runtime.getResolvedRunMode() == ZeQiRuntimeProperties.RunMode.DEV) {
            update.setAllowedOrigins(UPDATE_DEV_ORIGINS);
            update.setAllowedMethods(List.of("GET", "POST"));
            update.setAllowedHeaders(List.of("Content-Type", "X-ZeQi-Request"));
        }
        source.registerCorsConfiguration("/api/system/update/**", update);

        CorsConfiguration local = new CorsConfiguration(config);
        local.setAllowedOriginPatterns(List.of(
                "http://localhost:[*]", "http://127.0.0.1:[*]", "http://[::1]:[*]",
                "https://localhost:[*]", "https://127.0.0.1:[*]", "https://[::1]:[*]"));
        local.setAllowedOrigins(List.of("tauri://localhost", "https://tauri.localhost"));
        source.registerCorsConfiguration("/api/scoring/offers/**", local);
        source.registerCorsConfiguration("/api/resumes/sync-platform/**", local);
        source.registerCorsConfiguration("/api/platforms/*/expectations/**", local);
        source.registerCorsConfiguration("/api/platforms/*/favorites/**", local);
        source.registerCorsConfiguration("/api/*/sync-favorites", local);
        source.registerCorsConfiguration("/**", config);

        return new CorsFilter(source);
    }
}
