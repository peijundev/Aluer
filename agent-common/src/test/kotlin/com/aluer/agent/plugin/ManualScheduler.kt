package com.aluer.agent.plugin

import com.aluer.agent.plugin.client.AgentScheduler
import com.aluer.agent.plugin.client.CancelHandle
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 测试用手动调度器：记录所有调度任务，不依赖真实时钟，由测试代码显式触发。
 *
 * 这样心跳与重连的测试可以完全确定性执行（无需 Thread.sleep），也不会引入测试抖动。
 */
class ManualScheduler : AgentScheduler {

    /** 单个已调度任务；periodMillis 为 null 表示一次性任务 */
    data class Task(
        val delayMillis: Long,
        val periodMillis: Long?,
        val body: () -> Unit
    ) {
        @Volatile
        var cancelled: Boolean = false
    }

    private val lock = Any()
    private val taskList = CopyOnWriteArrayList<Task>()

    /** 是否已调用 shutdown() */
    @Volatile
    var isShutdown: Boolean = false
        private set

    override fun schedule(delayMillis: Long, task: () -> Unit): CancelHandle {
        val scheduled = Task(delayMillis, null, task)
        taskList.add(scheduled)
        return CancelHandle { scheduled.cancelled = true }
    }

    override fun scheduleAtFixedRate(
        initialDelayMillis: Long,
        periodMillis: Long,
        task: () -> Unit
    ): CancelHandle {
        val scheduled = Task(initialDelayMillis, periodMillis, task)
        taskList.add(scheduled)
        return CancelHandle { scheduled.cancelled = true }
    }

    override fun shutdown() {
        isShutdown = true
    }

    /** 所有尚未被取消的一次性任务（按调度顺序） */
    fun pendingSingles(): List<Task> = synchronized(lock) {
        taskList.filter { !it.cancelled && it.periodMillis == null }
    }

    /** 所有尚未被取消的固定周期任务（按调度顺序） */
    fun activePeriodics(): List<Task> = synchronized(lock) {
        taskList.filter { !it.cancelled && it.periodMillis != null }
    }

    /** 取出并执行最早提交的一个未取消一次性任务；没有则返回 false */
    fun runNextSingle(): Boolean {
        val task = pendingSingles().firstOrNull() ?: return false
        synchronized(lock) {
            taskList.remove(task)
        }
        task.body()
        return true
    }

    /** 执行当前第一个未取消的周期任务体，但不移除它（模拟一次定时触发） */
    fun runPeriodicOnce(): Boolean {
        val task = activePeriodics().firstOrNull() ?: return false
        task.body()
        return true
    }
}
