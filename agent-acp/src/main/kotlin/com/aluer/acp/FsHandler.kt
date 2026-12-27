package com.aluer.acp

import com.aluer.protocol.acp.JsonRpcErrorCodes
import com.aluer.protocol.acp.JsonRpcException
import com.aluer.protocol.acp.ReadTextFileParams
import com.aluer.protocol.acp.ReadTextFileResponse
import com.aluer.protocol.acp.WriteTextFileParams
import com.aluer.protocol.acp.WriteTextFileResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * ACP 文件系统回调处理器（Agent -> Client 的 fs/read_text_file、fs/write_text_file）。
 *
 * 所有文件访问都必须经由 [sandbox] 校验，确保 Agent 只能读写工作区内的文件；
 * 安全策略违规统一映射为 JSON-RPC 的 FS_ACCESS_DENIED，普通 IO 失败映射为 FS_IO_ERROR，
 * 让 Agent 能区分“被沙箱拒绝”和“文件系统错误”并作出不同处理。
 */
class FsHandler(private val sandbox: PathSandbox) {

    /** 沙箱根目录，供上层展示或审计。 */
    val workspaceRoot: java.nio.file.Path get() = sandbox.root

    /**
     * 处理 fs/read_text_file。
     *
     * 在 IO 调度器执行文件读取，避免阻塞事件循环；line/limit 支持按行切片读取大文件。
     */
    suspend fun readTextFile(params: ReadTextFileParams): ReadTextFileResponse = withContext(Dispatchers.IO) {
        try {
            val content = sandbox.readText(params.path, params.line, params.limit)
            ReadTextFileResponse(content = content)
        } catch (e: PathSandboxException) {
            throw JsonRpcException(JsonRpcErrorCodes.FS_ACCESS_DENIED, e.message ?: "路径访问被沙箱拒绝")
        } catch (e: IOException) {
            throw JsonRpcException(JsonRpcErrorCodes.FS_IO_ERROR, "读取文件失败: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /**
     * 处理 fs/write_text_file。
     *
     * 覆盖写入并自动创建沙箱内的父目录；内容大小与路径越界均由 [PathSandbox] 拦截。
     */
    suspend fun writeTextFile(params: WriteTextFileParams): WriteTextFileResponse = withContext(Dispatchers.IO) {
        try {
            sandbox.writeText(params.path, params.content)
            WriteTextFileResponse()
        } catch (e: PathSandboxException) {
            throw JsonRpcException(JsonRpcErrorCodes.FS_ACCESS_DENIED, e.message ?: "路径访问被沙箱拒绝")
        } catch (e: IOException) {
            throw JsonRpcException(JsonRpcErrorCodes.FS_IO_ERROR, "写入文件失败: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}
