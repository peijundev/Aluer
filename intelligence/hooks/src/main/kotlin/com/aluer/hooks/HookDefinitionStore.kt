package com.aluer.hooks

import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap

/**
 * Hook 定义内存注册表。
 *
 * <p>WHY：引擎启动后需要在没有 ACP Agent 的情况下也能正常列出/编辑 Hook 配置；
 * 本类只负责线程安全的内存 CRUD 与按触发点筛选，持久化与 Spring 集成由 engine-server 的
 * HookService 负责（后续可落盘到 Profile 配置目录）。</p>
 */
class HookDefinitionStore {

    private val lock = Any()
    private val definitions = ConcurrentHashMap<String, HookDefinition>()

    /** 保存（新建或覆盖）Hook 定义；定义不合法时抛出 IllegalArgumentException。 */
    fun save(definition: HookDefinition): HookDefinition {
        val normalized = definition.copy(updatedAt = System.currentTimeMillis())
        val errors = normalized.validate()
        require(errors.isEmpty()) { "Hook 定义不合法: ${errors.joinToString("; ")}" }
        synchronized(lock) {
            definitions[normalized.id] = normalized
        }
        return normalized
    }

    /** 删除 Hook 定义，返回是否存在并已删除。 */
    fun delete(id: String): Boolean {
        synchronized(lock) {
            return definitions.remove(id) != null
        }
    }

    fun get(id: String): HookDefinition? = definitions[id]

    /** 返回全部定义（按 id 排序，输出稳定）。 */
    fun list(): List<HookDefinition> = definitions.values.sortedBy { it.id }

    /** 返回某触发点下所有已启用的 Hook 定义。 */
    fun enabledFor(point: HookPoint): List<HookDefinition> =
        definitions.values.filter { it.point == point && it.enabled }.sortedBy { it.id }

    /**
     * 批量恢复持久化定义。
     *
     * WHY：启动恢复不能走 [save]——后者会把 updatedAt 改写为当前时间，导致磁盘上的更新时间被刷新；
     * 同时跳过不合法或 id 重复的条目，避免损坏文件阻断启动。
     */
    fun restore(restored: List<HookDefinition>) {
        synchronized(lock) {
            for (definition in restored) {
                if (definition.validate().isEmpty()) {
                    definitions[definition.id] = definition
                }
            }
        }
    }

    /** 清空全部定义（测试/重置使用）。 */
    fun clear() {
        synchronized(lock) {
            definitions.clear()
        }
    }
}

/**
 * Hook 运行历史环形缓冲（保留最近 N 条）。
 */
class HookRunHistory(private val capacity: Int = 200) {

    private val lock = Any()
    private val records = ArrayDeque<HookRunRecord>()

    fun add(record: HookRunRecord) {
        synchronized(lock) {
            records.addLast(record)
            while (records.size > capacity) {
                records.removeFirst()
            }
        }
    }

    /** 批量恢复运行历史；[records] 按从旧到新顺序传入，超出容量时保留最新的部分。 */
    fun restore(records: List<HookRunRecord>) {
        synchronized(lock) {
            for (record in records) {
                this.records.addLast(record)
            }
            while (this.records.size > capacity) {
                this.records.removeFirst()
            }
        }
    }

    /** 返回最近运行记录（最新在前）。 */
    fun recent(limit: Int = 50): List<HookRunRecord> {
        synchronized(lock) {
            return records.toList().asReversed().take(limit.coerceIn(1, capacity))
        }
    }

    /** 按 Hook 定义 id 过滤最近记录。 */
    fun recentByHook(hookId: String, limit: Int = 20): List<HookRunRecord> =
        recent(capacity).filter { it.hookId == hookId }.take(limit.coerceIn(1, capacity))

    fun clear() {
        synchronized(lock) {
            records.clear()
        }
    }
}
