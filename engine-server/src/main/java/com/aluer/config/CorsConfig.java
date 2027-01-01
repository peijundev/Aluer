package com.aluer.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

import java.util.Arrays;
import java.util.List;

/**
 * CORS 配置。
 *
 * <p>Web 控制台已移除，桌面端与管理工具不是浏览器跨域调用方；默认只允许本机回环来源，
 * 不再使用 `*` + 凭证的组合。确有跨域需要时通过
 * `serverguard.dashboard.allowed-origins`（逗号分隔的 origin pattern）显式扩展。</p>
 */
@Configuration
public class CorsConfig {

    /** 默认允许的本地回环来源模式（端口通配）。 */
    public static final List<String> LOOPBACK_ORIGIN_PATTERNS = List.of(
        "http://localhost:[*]",
        "https://localhost:[*]",
        "http://127.0.0.1:[*]",
        "https://127.0.0.1:[*]",
        "http://[::1]:[*]",
        "https://[::1]:[*]"
    );

    @Bean
    public CorsFilter corsFilter(@Value("${serverguard.dashboard.allowed-origins:}") String allowedOrigins) {
        CorsConfiguration corsConfig = new CorsConfiguration();
        corsConfig.setAllowedOriginPatterns(parseAllowedOrigins(allowedOrigins));
        corsConfig.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        corsConfig.setAllowedHeaders(List.of("*"));
        corsConfig.setAllowCredentials(true);
        corsConfig.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", corsConfig);
        return new CorsFilter(source);
    }

    public static List<String> parseAllowedOrigins(String raw) {
        if (raw == null || raw.isBlank()) {
            return LOOPBACK_ORIGIN_PATTERNS;
        }
        List<String> configured = Arrays.stream(raw.split(","))
            .map(String::trim)
            .filter(value -> !value.isEmpty())
            .toList();
        return configured.isEmpty() ? LOOPBACK_ORIGIN_PATTERNS : configured;
    }
}
