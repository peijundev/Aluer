package com.aluer.acp

import java.io.File
import java.nio.file.Path

/**
 * 测试公共夹具：以真实子进程方式启动 MockAcpAgent。
 *
 * WHY 通过 java -cp 启动而不是内存桩：
 * 任务要求做本地打靶试验，真实覆盖 ProcessBuilder 启动、stdio 管道、按行 JSON 编解码、
 * 子进程并发读写与进程清理，避免只在理想对象模型上“自测通过”。
 */

/** 构造启动 MockAcpAgent 的进程配置；classpath 转为绝对路径，避免子进程 cwd 改变后解析失败。 */
internal fun mockAgentConfig(
    workspace: Path,
    extraArgs: List<String> = emptyList()
): AcpProcessConfig {
    val javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString()
    val classpath = System.getProperty("java.class.path")
        .split(File.pathSeparator)
        .filter { it.isNotBlank() }
        .joinToString(File.pathSeparator) { entry ->
            Path.of(entry).toAbsolutePath().normalize().toString()
        }
    val command = listOf("-cp", classpath, "com.aluer.acp.testing.MockAcpAgent") + extraArgs
    return AcpProcessConfig(
        command = javaBin,
        args = command,
        cwd = workspace
    )
}

/** 启动 Mock Agent 并创建完整的 AcpClient（含 fs 沙箱与终端处理器）。 */
internal fun createMockClient(
    workspace: Path,
    permissionHandler: PermissionHandler = DefaultPermissionHandler(PermissionMode.AUTO_ALLOW),
    config: AcpClientConfig = AcpClientConfig(),
    extraArgs: List<String> = emptyList(),
    fsEnabled: Boolean = true,
    terminalEnabled: Boolean = true
): Pair<AcpClient, AcpProcessManager> {
    val manager = AcpProcessManager(mockAgentConfig(workspace, extraArgs))
    val client = AcpClient.create(
        processManager = manager,
        workspaceRoot = workspace,
        permissionHandler = permissionHandler,
        fsEnabled = fsEnabled,
        terminalEnabled = terminalEnabled,
        config = config
    )
    return client to manager
}
