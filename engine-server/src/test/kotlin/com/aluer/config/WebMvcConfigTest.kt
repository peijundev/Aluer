package com.aluer.config

import com.aluer.protocol.setup.SetupStatusDto
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.http.converter.HttpMessageConverter
import org.springframework.http.converter.json.KotlinSerializationJsonHttpMessageConverter
import org.springframework.mock.http.MockHttpOutputMessage

class WebMvcConfigTest {
    @Test
    fun `kotlinx 转换器始终输出默认字段以保持桌面协议稳定`() {
        val converters = mutableListOf<HttpMessageConverter<*>>(KotlinSerializationJsonHttpMessageConverter())
        WebMvcConfig().extendMessageConverters(converters)
        val converter = converters.single() as KotlinSerializationJsonHttpMessageConverter
        val message = MockHttpOutputMessage()
        converter.write(SetupStatusDto(enabled = true), MediaType.APPLICATION_JSON, message)
        val body = message.bodyAsString
        assertTrue(body.contains("\"phase\":\"NOT_CONFIGURED\""), body)
        assertTrue(body.contains("\"serverRunning\":false"), body)
        assertTrue(body.contains("\"rconConnected\":false"), body)
        assertTrue(body.contains("\"enabled\":true"), body)
    }
}
