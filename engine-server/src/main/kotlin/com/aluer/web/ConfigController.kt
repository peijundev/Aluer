package com.aluer.web

import com.aluer.config.AluerConfigService
import com.aluer.config.ConfigValidationException
import com.aluer.protocol.config.ConfigSnapshotDto
import com.aluer.protocol.config.ConfigUpdateResponseDto
import kotlinx.serialization.json.JsonElement
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * 全量配置中心接口（设置界面使用）。
 *
 * <p>GET 返回全部字段元数据与当前值（密钥脱敏）；PUT 保存修改到 `data/config/aluer.yml`
 * 并尽可能实时应用，需重启项通过 `restartRequired` 返回。</p>
 */
@RestController
@RequestMapping("/api/config")
class ConfigController(
    private val configService: AluerConfigService,
) {
    @GetMapping
    fun getConfig(): ConfigSnapshotDto = configService.snapshot()

    @PutMapping
    fun updateConfig(@RequestBody body: JsonElement): ResponseEntity<ConfigUpdateResponseDto> =
        ResponseEntity.ok(configService.update(body))

    @ExceptionHandler(ConfigValidationException::class)
    fun handleValidation(e: ConfigValidationException): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.status(HttpStatus.BAD_REQUEST).body(
            linkedMapOf("status" to "error", "message" to (e.message ?: "配置校验失败")),
        )

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun handleUnreadable(e: HttpMessageNotReadableException): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.status(HttpStatus.BAD_REQUEST).body(
            linkedMapOf("status" to "error", "message" to "请求体 JSON 格式无效"),
        )

    @ExceptionHandler(IllegalArgumentException::class)
    fun handleIllegalArgument(e: IllegalArgumentException): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.status(HttpStatus.BAD_REQUEST).body(
            linkedMapOf("status" to "error", "message" to (e.message ?: "请求参数无效")),
        )
}
