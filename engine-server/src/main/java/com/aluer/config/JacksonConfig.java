package com.aluer.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 统一 Jackson 序列化行为。
 *
 * <p>自托管 Setup DTO 与日志 DTO 包含 Kotlin 默认值字段（例如 phase=NOT_CONFIGURED、
 * serverRunning=false 等）；这些字段对桌面端协议语义必不可少，不能因为等于默认值被省略，
 * 因此显式要求始终输出全部属性。</p>
 */
@Configuration
public class JacksonConfig {

    @Bean
    public Jackson2ObjectMapperBuilderCustomizer aluerJacksonInclusionCustomizer() {
        return builder -> builder.serializationInclusion(JsonInclude.Include.ALWAYS);
    }
}
