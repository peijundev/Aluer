package com.aluer.web

import com.aluer.protocol.deployment.BedrockDeployRequest
import com.aluer.protocol.deployment.DeploymentOperationResponse
import com.aluer.protocol.deployment.DeploymentRuntimesResponse
import com.aluer.protocol.deployment.DeploymentTargetsResponse
import com.aluer.protocol.deployment.DeploymentTaskDto
import com.aluer.protocol.deployment.RuntimePrepareRequest
import com.aluer.selfhost.SetupException
import com.aluer.server.deployment.BedrockDeploymentService
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/** 基岩版部署向导与运行时供应 REST 接口。 */
@RestController
@RequestMapping("/api/deployment")
class DeploymentController(
    private val service: BedrockDeploymentService,
) {
    @GetMapping("/targets")
    fun targets(@RequestParam(required = false) edition: String?): DeploymentTargetsResponse =
        service.targets(edition)

    @GetMapping("/runtimes")
    fun runtimes(@RequestParam target: String): DeploymentRuntimesResponse = service.runtimes(target)

    @PostMapping("/runtimes/prepare")
    fun prepareRuntime(@RequestBody request: RuntimePrepareRequest): ResponseEntity<DeploymentTaskDto> =
        ResponseEntity.status(HttpStatus.ACCEPTED).body(service.prepareRuntime(request))

    @PostMapping("/instances")
    fun deploy(@RequestBody request: BedrockDeployRequest): ResponseEntity<DeploymentOperationResponse> =
        ResponseEntity.status(HttpStatus.ACCEPTED).body(service.deploy(request))

    @GetMapping("/tasks/{id}")
    fun task(@PathVariable id: String): DeploymentTaskDto = service.task(id)

    @PostMapping("/tasks/{id}/cancel")
    fun cancelTask(@PathVariable id: String): DeploymentTaskDto = service.cancelTask(id)

    @ExceptionHandler(SetupException::class)
    fun handleSetup(e: SetupException): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.status(e.httpStatus).body(
            linkedMapOf("status" to "error", "message" to (e.message ?: "部署操作失败")),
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
