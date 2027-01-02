package com.aluer.desktop.app

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * 桌面原生包的“同一数据目录只允许一个实例”锁。
 *
 * WHY：desktop Profile 的本地引擎与界面共享状态文件（instances.json、onboarding.json 等），
 * 双击两次可能在第二个实例中触发端口冲突或并发写坏数据。锁文件放在数据目录内，进程退出时
 * 由操作系统自动释放；这里用静态引用持有通道，避免 main 返回后 GC 关闭通道导致锁提前释放。
 *
 * 服务端/CLI 模式不加此锁，仍可由 systemd 等多实例方式管理。
 */
object DesktopInstanceLock {
    sealed interface Result {
        data object Acquired : Result
        data object AlreadyRunning : Result
        data class Failed(val message: String, val cause: Throwable? = null) : Result
    }

    private const val LOCK_FILE_NAME: String = ".desktop.lock"

    private data class Held(val file: Path, val channel: FileChannel, val lock: FileLock)

    @Volatile
    private var held: Held? = null

    @Synchronized
    @JvmStatic
    fun acquire(dataDir: Path): Result {
        val normalizedDir = dataDir.toAbsolutePath().normalize()
        val lockFile = normalizedDir.resolve(LOCK_FILE_NAME)
        var channel: FileChannel? = null
        return try {
            Files.createDirectories(normalizedDir)
            channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
            val lock = try {
                channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            }
            if (lock == null) {
                runCatching { channel.close() }
                Result.AlreadyRunning
            } else {
                held = Held(lockFile, channel, lock)
                Result.Acquired
            }
        } catch (e: IOException) {
            runCatching { channel?.close() }
            Result.Failed(e.message ?: "无法创建桌面实例锁", e)
        } catch (e: SecurityException) {
            runCatching { channel?.close() }
            Result.Failed(e.message ?: "无权限创建桌面实例锁", e)
        }
    }

    /** 仅测试使用：释放当前 JVM 持有的锁。 */
    @Synchronized
    @JvmStatic
    fun releaseForTest() {
        held?.let { current ->
            runCatching { current.lock.release() }
            runCatching { current.channel.close() }
        }
        held = null
    }
}
