package com.aluer.env

import com.aluer.protocol.env.EnvironmentProfile
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * 解析后的环境变量集合。
 *
 * WHY：同时暴露两份视图而不是一份：
 * - [variables] 是明文，只允许交给 `ProcessBuilder.environment()` 或引擎注入逻辑使用；
 * - [redactedVariables] 可安全用于日志、UI 与导出。
 * 并且覆写 [toString] 使其只输出脱敏视图，防止调试打印或异常消息意外把明文凭据带进日志。
 */
data class ResolvedEnvironment(
    /** 最终合并后的明文环境变量（按优先级覆盖后的结果），用于注入子进程/引擎。 */
    val variables: Map<String, String>,
    /** 与 [variables] 等价的脱敏视图，敏感键与包含已知密钥值的条目均被替换为掩码。 */
    val redactedVariables: Map<String, String>,
    /** 被认定为敏感变量的键名集合（显式 secretRefs + tokenRef/passwordRef + 常见敏感键名规则）。 */
    val secretKeys: Set<String>,
    /** 实际成功读取并合并的 dotenv 文件（按加载顺序）。 */
    val loadedDotenvFiles: List<Path>,
    /** Profile 声明但不存在/不可读而被跳过的 dotenv 文件。 */
    val missingDotenvFiles: List<Path>,
    /** 解析过程中的非致命警告（缺失文件、缺失变量、循环引用等）。 */
    val warnings: List<String>
) {
    /**
     * 返回注入子进程或引擎所需的环境变量 Map。
     *
     * WHY：单独命名一个方法强调「这是明文、仅用于注入」，避免调用方直接把 `variables` 塞进日志。
     */
    fun toInjectionMap(): Map<String, String> = variables

    /**
     * 覆写 toString 仅输出脱敏视图。
     *
     * WHY：data class 默认 toString 会打印明文，而该对象经常在调试日志或异常堆栈中被隐式打印，
     * 覆写后可以确保任何字符串化输出都不泄露密钥。
     */
    override fun toString(): String =
        "ResolvedEnvironment(variables=$redactedVariables, secretKeys=$secretKeys, " +
            "loadedDotenvFiles=$loadedDotenvFiles, missingDotenvFiles=$missingDotenvFiles, " +
            "warnings=$warnings)"
}

/**
 * 环境变量优先级解析器。
 *
 * WHY：现场部署中同一个变量可能同时出现在进程环境、多个 .env 文件与 Profile 内联变量中，
 * 必须明确优先级才能保证行为可预测。约定与常见工具链一致：
 *
 *     进程环境  <  profile.env.dotenvFiles（按声明顺序，后者覆盖前者）  <  profile.env.vars（内联）
 *
 * 例如 Profile 里写死的 `SERVER_PORT=25565` 应覆盖宿主机环境里的同名变量；后面的 `.env.local`
 * 应覆盖前面的 `.env`；进程环境则作为最低优先级兜底（也用于 `${VAR}` 展开的回退查询）。
 */
class EnvironmentVariableResolver(
    private val dotenvParser: DotenvParser = DotenvParser(),
    private val redactor: SecretRedactor = SecretRedactor()
) {

    /**
     * 解析 Profile 对应的最终环境变量。
     *
     * @param profile 待解析的 Environment Profile
     * @param processEnvironment 最低优先级的进程环境（默认取当前 JVM 环境；测试可注入受控 Map）
     * @param baseDir dotenv 相对路径的解析基准目录；为空时依次回退到 Profile 的 workspaces.cwd、
     *                当前工作目录
     */
    fun resolve(
        profile: EnvironmentProfile,
        processEnvironment: Map<String, String> = System.getenv(),
        baseDir: Path? = null
    ): ResolvedEnvironment {
        val warnings = LinkedHashSet<String>()
        val loadedFiles = mutableListOf<Path>()
        val missingFiles = mutableListOf<Path>()

        // 1) 以进程环境作为最底层；新建 LinkedHashMap 避免修改调用方传入的 Map。
        val merged = LinkedHashMap<String, String>(processEnvironment)

        // 2) 确定相对路径基准：显式 baseDir 优先，其次 Profile 的 cwd，最后当前工作目录。
        val base = resolveBaseDirectory(profile, baseDir)

        // 3) 按声明顺序逐个加载 dotenv 文件；每个文件解析时能看到前面已合并的变量，
        //    使后续 .env 中的 ${VAR} 可以引用进程环境或前序文件的值。
        for (rawPath in profile.env.dotenvFiles) {
            val trimmed = rawPath.trim()
            if (trimmed.isEmpty()) {
                warnings.add("Profile env.dotenvFiles 中存在空白路径，已忽略")
                continue
            }
            val path = try {
                resolveDotenvPath(trimmed, base)
            } catch (ex: InvalidPathException) {
                warnings.add("dotenv 文件路径非法：$trimmed（${ex.message}），已跳过")
                continue
            }
            if (!Files.isRegularFile(path)) {
                missingFiles.add(path)
                warnings.add("dotenv 文件不存在或不是普通文件：$path，已跳过")
                continue
            }
            if (!Files.isReadable(path)) {
                missingFiles.add(path)
                warnings.add("dotenv 文件不可读：$path，已跳过")
                continue
            }
            try {
                val parsed = dotenvParser.parseFile(path, merged)
                merged.putAll(parsed.values)
                loadedFiles.add(path)
                for (warning in parsed.warnings) {
                    warnings.add("[$path] $warning")
                }
            } catch (ex: Exception) {
                // 单个文件读取失败不应中断整个载入流程，记录警告后继续加载其余来源。
                missingFiles.add(path)
                warnings.add("读取 dotenv 文件失败：$path（${ex.message ?: ex::class.simpleName}），已跳过")
            }
        }

        // 4) Profile 内联变量优先级最高，直接覆盖同名键。
        for ((key, value) in profile.env.vars) {
            if (key.isBlank()) {
                warnings.add("Profile env.vars 中存在空白变量名，已忽略")
                continue
            }
            merged[key] = value
        }

        // 5) 计算敏感键集合：显式声明（secretRefs / tokenRef / passwordRef）与常见敏感键名规则取并集。
        val explicitRefs = buildList {
            addAll(profile.env.secretRefs)
            if (profile.engine.tokenRef.isNotBlank()) add(profile.engine.tokenRef)
            if (profile.minecraft.rcon.passwordRef.isNotBlank()) add(profile.minecraft.rcon.passwordRef)
        }
        val normalizedRefs = explicitRefs.map { it.trim().uppercase() }.filter { it.isNotEmpty() }.toSet()

        val secretKeys = merged.keys.filter { key ->
            key.trim().uppercase() in normalizedRefs || redactor.isSensitiveKey(key)
        }.toSet()

        // 6) 生成脱敏视图：除按敏感键掩码外，还把敏感键对应的明文值交给脱敏器，
        //    以便清除被拼进其他普通变量值里的密钥（例如连接串中的密码）。
        val secretValues = secretKeys.mapNotNull { merged[it] }.filter { it.isNotEmpty() }
        val redacted = redactor.redactMap(merged, explicitRefs, secretValues)

        return ResolvedEnvironment(
            variables = merged,
            redactedVariables = redacted,
            secretKeys = secretKeys,
            loadedDotenvFiles = loadedFiles,
            missingDotenvFiles = missingFiles,
            warnings = warnings.toList()
        )
    }

    /** 解析 dotenv 相对路径的基准目录；路径为空或非法时回退到当前工作目录。 */
    private fun resolveBaseDirectory(profile: EnvironmentProfile, baseDir: Path?): Path {
        baseDir?.let { return it.toAbsolutePath().normalize() }

        val cwdFromProfile = profile.workspaces.cwd.trim()
        if (cwdFromProfile.isNotEmpty()) {
            runCatching { Path.of(cwdFromProfile).toAbsolutePath().normalize() }
                .getOrNull()
                ?.let { return it }
        }
        return Path.of("").toAbsolutePath().normalize()
    }

    /** 把 Profile 中声明的路径解析为绝对路径：绝对路径直接规范化，相对路径拼接基准目录。 */
    private fun resolveDotenvPath(rawPath: String, base: Path): Path {
        val candidate = Path.of(rawPath)
        return if (candidate.isAbsolute) {
            candidate.normalize()
        } else {
            base.resolve(candidate).normalize()
        }
    }
}
