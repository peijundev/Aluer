package com.aluer.config

import kotlinx.serialization.json.Json
import org.springframework.context.annotation.Configuration
import org.springframework.http.converter.HttpMessageConverter
import org.springframework.http.converter.json.KotlinSerializationJsonHttpMessageConverter
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

/**
 * Spring MVC kotlinx.serialization 转换器配置。
 *
 * WHY：Spring Framework 6.1 默认注册的 KotlinSerializationJsonHttpMessageConverter 使用
 * `encodeDefaults=false`，会把等于默认值的 @Serializable DTO 字段省略（例如 phase 默认值、
 * serverRunning=false 等），破坏桌面端自托管状态协议。这里替换为 `encodeDefaults=true` 的
 * Json 实例，保证所有协议字段稳定输出；请求体解析同时保持 ignoreUnknownKeys 前向兼容。
 */
@Configuration(proxyBeanMethods = false)
class WebMvcConfig : WebMvcConfigurer {
    private val protocolJson: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        explicitNulls = true
    }

    override fun extendMessageConverters(converters: MutableList<HttpMessageConverter<*>>) {
        val index = converters.indexOfFirst { it is KotlinSerializationJsonHttpMessageConverter }
        val configured = KotlinSerializationJsonHttpMessageConverter(protocolJson)
        if (index >= 0) {
            converters[index] = configured
        } else {
            converters.add(0, configured)
        }
    }
}
