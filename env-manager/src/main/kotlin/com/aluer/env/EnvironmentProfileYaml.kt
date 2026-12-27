package com.aluer.env

import com.aluer.protocol.env.EnvironmentProfile
import com.aluer.protocol.env.EnvironmentProfileMapping
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.representer.Representer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * Environment Profile 的 YAML 编解码器。
 *
 * WHY：Profile 需要人工编辑，YAML 比 JSON 更适合写注释和分层配置。但 kotlinx.serialization
 * 只认识 JSON，所以采用「SnakeYAML 解析为 Map -> 转 JsonElement -> kotlinx.serialization 解码」
 * 的桥接方式：
 * - 解析使用 [SafeConstructor]，禁止 `!!java.lang.Runtime` 等任意类型实例化，避免读取不可信
 *   YAML 时发生代码执行风险；
 * - Map 的非字符串键（SnakeYAML 会把 `1:` 解析为 Int）由 [EnvironmentProfileMapping] 统一转字符串；
 * - 值为 null 的字段会被省略，从而回退到 [EnvironmentProfile] 的默认值；
 * - 编码时先把 Profile 转为普通 Map/List/标量，再交给 SnakeYAML 输出块风格 YAML。
 */
object EnvironmentProfileYaml {

    /**
     * 构造线程安全的 Yaml 实例。
     *
     * WHY：SnakeYAML 的 Yaml 实例不是线程安全的，而本对象是全局单例；每次调用新建实例虽然
     * 略有一点开销，但远小于一次文件 IO/解析，且可以彻底避免并发测试或并发导出时的状态竞争。
     */
    private fun createYaml(): Yaml {
        val loaderOptions = LoaderOptions().apply {
            // 允许重复键（后者覆盖前者），与 JSON/kotlinx 的宽容解析行为保持一致。
            isAllowDuplicateKeys = true
            // 限制别名展开规模，防止恶意 YAML 利用别名炸弹耗尽内存。
            maxAliasesForCollections = 50
        }
        val dumperOptions = DumperOptions().apply {
            defaultFlowStyle = DumperOptions.FlowStyle.BLOCK
            isPrettyFlow = true
            indent = 2
            width = 120
            isProcessComments = false
        }
        return Yaml(SafeConstructor(loaderOptions), Representer(dumperOptions), dumperOptions)
    }

    /**
     * 将 Profile 编码为 YAML 字符串。
     *
     * WHY：输出块风格并把所有字段（含默认值）显式写出，方便运营人员对照修改；字段顺序由
     * Profile 数据类定义顺序决定，保持稳定。
     */
    fun encode(profile: EnvironmentProfile): String {
        val map = EnvironmentProfileMapping.encodeToMap(profile)
        return createYaml().dump(map)
    }

    /**
     * 从 YAML 字符串解析 Profile。
     *
     * @throws IllegalArgumentException 内容为空、根节点不是映射或字段类型不匹配时抛出
     */
    fun decode(yamlContent: String): EnvironmentProfile {
        val loaded = try {
            createYaml().load<Any?>(yamlContent)
        } catch (ex: Exception) {
            throw IllegalArgumentException("无法解析 YAML 内容：${ex.message ?: ex::class.simpleName}", ex)
        }
        val map = loaded as? Map<*, *>
            ?: throw IllegalArgumentException(
                "Environment Profile YAML 根节点必须是映射（key: value），实际为 " +
                    (loaded?.let { it::class.simpleName } ?: "空内容")
            )
        return try {
            EnvironmentProfileMapping.decodeFromMap(map)
        } catch (ex: Exception) {
            throw IllegalArgumentException("YAML 字段与 EnvironmentProfile 模型不匹配：${ex.message}", ex)
        }
    }

    /** 从 YAML 文件读取并解析 Profile（UTF-8）。 */
    fun decodeFile(path: Path): EnvironmentProfile =
        decode(Files.readString(path, StandardCharsets.UTF_8))

    /** 将 Profile 以 YAML 形式写入指定文件（UTF-8）。 */
    fun encodeToFile(profile: EnvironmentProfile, path: Path) {
        Files.writeString(path, encode(profile), StandardCharsets.UTF_8)
    }
}
