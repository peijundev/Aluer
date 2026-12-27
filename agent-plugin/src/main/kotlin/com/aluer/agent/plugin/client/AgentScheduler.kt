package com.aluer.agent.plugin.client

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 可取消句柄：屏蔽 ScheduledFuture 细节，便于测试用实现返回轻量句柄。
 */
fun interface CancelHandle {
    fun cancel()

    companion object {
        /** 空实现，用于已经执行完毕或无需取消的一次性任务。 */
        val NOOP: CancelHandle = CancelHandle { }
    }
}

/**
 * AgentClient 使用的定时调度抽象。
 *
 * 抽出该接口是为了让心跳与重连的定时逻辑可以在单元测试中手动触发，而不是依赖真实时钟 sleep，
 * 同时生产实现仍然基于标准 ScheduledExecutorService（单线程、守护线程）。
 */
interface AgentScheduler {

    /** 在 delayMillis 毫秒后执行一次 task。 */
    fun schedule(delayMillis: Long, task: () -> Unit): CancelHandle

    /** 在 initialDelayMillis 毫秒后首次执行，之后每 periodMillis 毫秒执行一次 task。 */
    fun scheduleAtFixedRate(
        initialDelayMillis: Long,
        periodMillis: Long,
        task: () -> Unit
    ): CancelHandle

    /** 停止调度器（关闭底层线程池）。 */
    fun shutdown()
}

/**
 * 生产用调度器实现：单线程 ScheduledExecutorService。
 *
 * 单线程设计保证心跳、重连等任务按提交顺序串行执行，避免并发状态竞争；
 * 线程命名为 aluer-agent-v2 并设为守护线程，插件卸载或服务器关闭时不会阻止 JVM 退出。
 */
class ExecutorAgentScheduler(
    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "aluer-agent-v2").apply { isDaemon = true }
    }
) : AgentScheduler {

    /**
     * 提交一次性任务；任务包装了异常兜底，防止某次回调异常导致后续调度全部静默失效。
     */
    override fun schedule(delayMillis: Long, task: () -> Unit): CancelHandle {
        val safeDelay = delayMillis.coerceAtLeast(0L)
        val future: ScheduledFuture<*> = executor.schedule(
            {
                runSafely(task)
            },
            safeDelay,
            TimeUnit.MILLISECONDS
        )
        return future.asCancelHandle()
    }

    /**
     * 提交固定周期任务。周期至少 1ms，避免非法参数使调度器抛异常。
     */
    override fun scheduleAtFixedRate(
        initialDelayMillis: Long,
        periodMillis: Long,
        task: () -> Unit
    ): CancelHandle {
        val safeInitial = initialDelayMillis.coerceAtLeast(0L)
        val safePeriod = periodMillis.coerceAtLeast(1L)
        val future: ScheduledFuture<*> = executor.scheduleAtFixedRate(
            {
                runSafely(task)
            },
            safeInitial,
            safePeriod,
            TimeUnit.MILLISECONDS
        )
        return future.asCancelHandle()
    }

    override fun shutdown() {
        executor.shutdownNow()
    }

    /**
     * 任务执行兜底：调度线程中的未捕获异常会终止后续固定周期执行，因此这里必须吞掉并记录。
     * 此处不依赖具体日志框架，避免调度器与业务日志强耦合；业务侧任务自身会记录详细日志。
     */
    private fun runSafely(task: () -> Unit) {
        try {
            task()
        } catch (_: Throwable) {
            // 业务任务内部已做异常处理；此处仅防止异常逃逸终止调度线程
        }
    }

    private fun ScheduledFuture<*>.asCancelHandle(): CancelHandle {
        val cancelled = AtomicBoolean(false)
        return CancelHandle {
            if (cancelled.compareAndSet(false, true)) {
                cancel(false)
            }
        }
    }
}
