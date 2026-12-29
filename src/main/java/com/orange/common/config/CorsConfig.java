package com.orange.common.config;

import com.orange.service.OAuthClientOriginCache;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

import java.util.List;

/**
 * 全局 CORS 配置。默认允许任意 Origin，开启白名单后只允许已审批的 Origin。
 *
 * @author UserCenter
 */
@Configuration
public class CorsConfig {

    /**
     * 创建 CORS 配置源。开启白名单时，从内存快照检查当前请求的 Origin。
     *
     * @param originCache 已审批 Origin 缓存
     * @param originAllowlistEnabled 是否启用 Origin 白名单
     * @return CORS 配置源
     */
    @Bean
    public CorsConfigurationSource oauthCorsConfigurationSource(
            OAuthClientOriginCache originCache,
            @Value("${cors.origin-allowlist-enabled:false}") boolean originAllowlistEnabled) {
        return request -> {
            CorsConfiguration configuration = new CorsConfiguration();
            if (originAllowlistEnabled) {
                String origin = request.getHeader(HttpHeaders.ORIGIN);
                configuration.setAllowedOrigins(originCache.isAllowed(origin) ? List.of(origin) : List.of());
            } else {
                configuration.setAllowedOriginPatterns(List.of("*"));
            }
            configuration.setAllowedMethods(List.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
            configuration.setAllowedHeaders(List.of("*"));
            configuration.setExposedHeaders(List.of("X-Request-Id"));
            configuration.setAllowCredentials(true);
            return configuration;
        };
    }

    /**
     * 在 MVC 拦截器之前处理预检和实际跨域请求。
     *
     * @param configurationSource 动态 CORS 配置源
     * @return CORS 过滤器
     */
    @Bean
    public CorsFilter corsFilter(
            @Qualifier("oauthCorsConfigurationSource") CorsConfigurationSource configurationSource) {
        return new CorsFilter(configurationSource);
    }
}
