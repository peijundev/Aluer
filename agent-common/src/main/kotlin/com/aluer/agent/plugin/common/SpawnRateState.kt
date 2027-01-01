package com.aluer.agent.plugin.common

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 跨平台生成速率状态。
 *
 * Minecraft 原版通过生物类别（MobCategory / SpawnGroup）的每区块上限决定自然生成数量；
 * 这里按 `rate / 5.0` 缩放所有类别的上限（5 为原版默认，0 彻底禁止自然生成），
 * 让 Fabric/Forge/NeoForge 的 SET_SPAWN_RATE 真正生效，而不是只保存一个未使用的字段。
 */
object SpawnRateState {
    const val DEFAULT_RATE: Int = 5
    const val MAX_RATE: Int = 100

    @Volatile
    @JvmStatic
    var currentRate: Int = DEFAULT_RATE

    private val originals = ConcurrentHashMap<String, Map<String, Int>>()

    @JvmStatic
    fun multiplier(rate: Int = currentRate): Double {
        return rate.coerceIn(0, MAX_RATE).toDouble() / DEFAULT_RATE.toDouble()
    }

    /**
     * 更新生成速率并缩放指定枚举的生物上限。
     *
     * @param className 平台生物类别枚举类名（Yarn: net.minecraft.entity.SpawnGroup；
     *                  Mojmap: net.minecraft.world.entity.MobCategory）
     * @param capacityMethod 返回当前上限的无参方法名
     * @param capacityField 保存上限的实例字段名
     * @return 是否成功应用到游戏内生物上限
     */
    @JvmStatic
    fun setRate(
        rate: Int,
        className: String,
        capacityMethod: String,
        capacityField: String,
    ): Boolean {
        val previous = currentRate
        currentRate = rate.coerceIn(0, MAX_RATE)
        if (applyMobCapScaling(className, capacityMethod, capacityField)) {
            return true
        }
        currentRate = previous
        applyMobCapScaling(className, capacityMethod, capacityField)
        return false
    }

    @JvmStatic
    fun applyMobCapScaling(
        className: String,
        capacityMethod: String,
        capacityField: String,
    ): Boolean {
        return try {
            val enumClass = Class.forName(className)
            val values = enumClass.enumConstants ?: return false
            val method = enumClass.methods.firstOrNull {
                it.name == capacityMethod && it.parameterCount == 0
            } ?: return false
            val field = enumClass.getDeclaredField(capacityField).apply { isAccessible = true }
            val defaults = originals.getOrPut(className) {
                values.filterIsInstance<Enum<*>>().associate { value ->
                    value.name to (method.invoke(value) as Number).toInt()
                }
            }
            val factor = multiplier()
            for (value in values) {
                val name = (value as? Enum<*>)?.name ?: continue
                val base = defaults[name] ?: continue
                if (base <= 0) continue
                val scaled = if (currentRate <= 0) 0 else max(1, (base * factor).roundToInt())
                field.set(value, scaled)
            }
            true
        } catch (error: Throwable) {
            false
        }
    }
}
