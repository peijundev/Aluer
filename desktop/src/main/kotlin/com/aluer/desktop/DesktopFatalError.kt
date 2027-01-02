package com.aluer.desktop

import com.aluer.paths.AluerPaths
import java.awt.GraphicsEnvironment
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.OffsetDateTime
import javax.swing.JOptionPane
import javax.swing.SwingUtilities

/**
 * 桌面分发版在无控制台环境下的启动失败反馈。
 *
 * WHY：原生包由图形启动器启动时没有终端，Spring Boot 或 Compose 初始化失败若只写日志，
 * 用户只会看到窗口没出现。这里把完整异常写入数据目录的 `logs/launcher.log`，并在有显示
 * 环境时弹窗给出可读原因与日志路径；无显示环境或对话框本身失败时静默降级为仅写日志。
 */
object DesktopFatalError {
    const val LOG_FILE_NAME: String = "launcher.log"

    /** 记录并展示启动失败，返回实际写入的日志文件路径（写入失败时返回 null）。 */
    @JvmStatic
    @JvmOverloads
    fun report(
        message: String,
        throwable: Throwable? = null,
        title: String = "Aluer 启动失败",
    ): Path? {
        val logFile = appendLog(message, throwable)
        val detail = buildString {
            appendLine(message)
            if (throwable != null) {
                appendLine()
                appendLine("原因：${throwable.message ?: throwable.javaClass.name}")
            }
            if (logFile != null) {
                appendLine()
                appendLine("详细日志：$logFile")
            }
        }.trim()
        showDialog(title, detail)
        return logFile
    }

    /** 仅展示提示（例如重复启动），不写错误日志。 */
    @JvmStatic
    fun showDialog(title: String, message: String) {
        runCatching {
            if (GraphicsEnvironment.isHeadless()) return
            val show = Runnable {
                runCatching {
                    JOptionPane.showMessageDialog(null, message, title, JOptionPane.ERROR_MESSAGE)
                }
            }
            if (SwingUtilities.isEventDispatchThread()) {
                show.run()
            } else {
                SwingUtilities.invokeAndWait(show)
            }
        }
    }

    private fun appendLog(message: String, throwable: Throwable?): Path? {
        val candidates = buildList {
            runCatching { AluerPaths.logsDir() }.getOrNull()?.let { add(it.resolve(LOG_FILE_NAME)) }
            runCatching {
                AluerPaths.defaultUserHome()?.resolve(".aluer")?.resolve("logs")?.resolve(LOG_FILE_NAME)
            }.getOrNull()?.let { add(it) }
            add(Path.of(System.getProperty("java.io.tmpdir").orEmpty().ifBlank { "." }).resolve("aluer-${LOG_FILE_NAME}"))
        }
        val text = buildString {
            appendLine("[${OffsetDateTime.now()}] $message")
            if (throwable != null) {
                appendLine(throwable.stackTraceToString())
            }
            appendLine()
        }
        for (file in candidates) {
            val written = runCatching {
                Files.createDirectories(file.parent)
                Files.writeString(
                    file,
                    text,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.APPEND,
                )
                file.toAbsolutePath().normalize()
            }.getOrNull()
            if (written != null) return written
        }
        return null
    }
}
