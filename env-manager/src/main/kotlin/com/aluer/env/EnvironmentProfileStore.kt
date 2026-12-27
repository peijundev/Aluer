package com.aluer.env

import com.aluer.protocol.env.EnvironmentProfile
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * Environment Profile 持久化存储。
 *
 * WHY：Profile 有两个来源，分别服务不同场景：
 * - **用户级**：`~/.aluer/envs/<id>.yaml`，保存个人机器上的多套环境（如 dev、prod、lobby）；
 * - **项目级**：`<projectDir>/.aluer/env.yaml`，随仓库分发给团队，描述该项目默认环境。
 *
 * 安全设计：
 * 1. 用户级文件名来自 profile id，必须通过严格 slug 校验，防止 `../` 路径穿越写出到目录外；
 * 2. 写入采用「同目录临时文件 + 原子移动」，避免进程崩溃时留下半截 YAML；
 * 3. 在支持 POSIX 权限的平台上把文件权限收紧为仅属主可读写（600），因为 Profile 内联变量
 *    仍有可能包含敏感值；
 * 4. 导出能力默认走 [SecretRedactor]，确保导出文件不包含任何敏感明文。
 */
class EnvironmentProfileStore(
    /** 用户主目录；测试时注入临时目录，避免污染真实 ~/.aluer。 */
    private val homeDir: Path = Path.of(System.getProperty("user.home")),
    private val redactor: SecretRedactor = SecretRedactor()
) {

    companion object {
        /** Profile id 允许的字符集：字母数字开头，后接字母数字、点、下划线、连字符，最长 128。 */
        private val PROFILE_ID_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")

        /** 用户级 Profile 存放目录名。 */
        private const val ALUER_DIR = ".aluer"

        /** 用户级 Profile 子目录名。 */
        private const val ENVS_DIR = "envs"

        /** 项目级 Profile 相对路径。 */
        private const val PROJECT_PROFILE = ".aluer/env.yaml"
    }

    /** 用户级 Profile 目录：`<home>/.aluer/envs`。 */
    val globalEnvsDirectory: Path
        get() = homeDir.toAbsolutePath().normalize().resolve(ALUER_DIR).resolve(ENVS_DIR)

    /**
     * 计算用户级 Profile 文件路径。
     *
     * WHY：在拼接路径前先校验 id，阻止 `../` 或绝对路径风格的 id 逃逸出 envs 目录。
     */
    fun userProfilePath(profileId: String): Path {
        validateProfileId(profileId)
        return globalEnvsDirectory.resolve("$profileId.yaml")
    }

    /** 计算项目级 Profile 文件路径：`<projectDir>/.aluer/env.yaml`。 */
    fun projectProfilePath(projectDir: Path): Path =
        projectDir.toAbsolutePath().normalize().resolve(PROJECT_PROFILE)

    /**
     * 读取用户级 Profile。
     *
     * @return 文件不存在时返回 null；文件存在但解析失败时抛出 [IllegalStateException]
     *         （WHY：损坏的配置文件应当显式暴露，而不是被当作「不存在」静默覆盖）
     */
    fun loadUserProfile(profileId: String): EnvironmentProfile? {
        val path = userProfilePath(profileId)
        if (!Files.isRegularFile(path)) return null
        return decodeFileOrThrow(path)
    }

    /** 读取项目级 Profile；文件不存在返回 null。 */
    fun loadProjectProfile(projectDir: Path): EnvironmentProfile? {
        val path = projectProfilePath(projectDir)
        if (!Files.isRegularFile(path)) return null
        return decodeFileOrThrow(path)
    }

    /**
     * 按 id 加载 Profile：优先用户级 `<home>/.aluer/envs/<id>.yaml`；
     * 若用户级不存在且提供了 projectDir，则回退检查项目级 `.aluer/env.yaml`
     * （仅当其 id 与请求 id 一致，避免把别的 Profile 误当作目标）。
     */
    fun load(profileId: String, projectDir: Path? = null): EnvironmentProfile? {
        validateProfileId(profileId)
        loadUserProfile(profileId)?.let { return it }
        if (projectDir != null) {
            val projectProfile = loadProjectProfile(projectDir)
            if (projectProfile != null && projectProfile.id == profileId) {
                return projectProfile
            }
        }
        return null
    }

    /**
     * 列出用户级存储中所有可用的 Profile id（按文件名排序）。
     *
     * WHY：只返回能通过 slug 校验的文件名，忽略临时文件与其他杂项，供 UI 列出可选 Profile。
     */
    fun listUserProfileIds(): List<String> {
        val dir = globalEnvsDirectory
        if (!Files.isDirectory(dir)) return emptyList()
        return try {
            Files.list(dir).use { stream ->
                stream
                    .filter { Files.isRegularFile(it) }
                    .map { it.fileName.toString() }
                    .filter { it.endsWith(".yaml") }
                    .map { it.removeSuffix(".yaml") }
                    .filter { PROFILE_ID_PATTERN.matches(it) }
                    .sorted()
                    .toList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * 保存用户级 Profile 到 `~/.aluer/envs/<id>.yaml`。
     *
     * WHY：以 id 作为文件名前必须再次校验，防止调用方传入构造好的恶意 id。
     */
    /** 保存 Profile 的默认入口：默认写入用户级存储 `~/.aluer/envs/<id>.yaml`。 */
    fun save(profile: EnvironmentProfile) {
        saveUserProfile(profile)
    }

    fun saveUserProfile(profile: EnvironmentProfile) {
        val path = userProfilePath(profile.id)
        writeAtomically(path, EnvironmentProfileYaml.encode(profile))
    }

    /** 保存项目级 Profile 到 `<projectDir>/.aluer/env.yaml`。 */
    fun saveProjectProfile(profile: EnvironmentProfile, projectDir: Path) {
        // 项目级文件虽然不以 id 命名，但仍要求 id 为合法 slug，保证后续可迁移到用户级存储。
        validateProfileId(profile.id)
        val path = projectProfilePath(projectDir)
        writeAtomically(path, EnvironmentProfileYaml.encode(profile))
    }

    /**
     * 导出脱敏后的 YAML 字符串。
     *
     * WHY：导出文件可能被分享、提交或上传，必须经由 [SecretRedactor.redactProfile] 处理，
     * 清理 env.vars / MCP env / ACP envVars 中的敏感值以及混入文本字段的已知密钥明文，
     * 同时保留 tokenRef/passwordRef/secretRefs 等变量名引用。
     */
    fun exportRedacted(
        profile: EnvironmentProfile,
        secretValues: Collection<String> = emptyList()
    ): String {
        val redacted = redactor.redactProfile(profile, secretValues)
        return EnvironmentProfileYaml.encode(redacted)
    }

    /** 将脱敏后的 Profile YAML 写入指定文件（原子写 + 属主只读写权限）。 */
    fun exportRedactedToFile(
        profile: EnvironmentProfile,
        target: Path,
        secretValues: Collection<String> = emptyList()
    ) {
        writeAtomically(target.toAbsolutePath().normalize(), exportRedacted(profile, secretValues))
    }

    /** 校验 Profile id 合法性；不合法时抛出 [IllegalArgumentException]。 */
    fun validateProfileId(profileId: String) {
        val trimmed = profileId.trim()
        require(trimmed.isNotEmpty()) { "Profile id 不能为空" }
        require(trimmed == profileId) { "Profile id 不能包含首尾空白：'$profileId'" }
        require(PROFILE_ID_PATTERN.matches(profileId)) {
            "Profile id 不合法：'$profileId'，只允许字母数字开头并包含字母数字、点、下划线、连字符（最长 128 字符）"
        }
    }

    /** 从文件读取并解析 Profile，把底层异常包装为带路径上下文的 [IllegalStateException]。 */
    private fun decodeFileOrThrow(path: Path): EnvironmentProfile {
        return try {
            EnvironmentProfileYaml.decodeFile(path)
        } catch (ex: Exception) {
            throw IllegalStateException("无法解析 Profile 文件 $path：${ex.message ?: ex::class.simpleName}", ex)
        }
    }

    /**
     * 原子写入 UTF-8 文本并尽量收紧文件权限。
     *
     * WHY：
     * - 先写同目录临时文件再原子替换，确保读者要么看到旧文件、要么看到完整新文件；
     * - 临时文件先设 600 权限再写入内容，避免出现「内容已写、权限还没收紧」的窗口期；
     * - POSIX 权限在 Windows 等平台不支持时静默忽略，不影响功能。
     */
    private fun writeAtomically(target: Path, content: String) {
        val parent = target.parent
        if (parent != null) Files.createDirectories(parent)
        val temp = Files.createTempFile(parent, ".${target.fileName}.", ".tmp")
        try {
            restrictPermissions(temp)
            Files.writeString(temp, content, StandardCharsets.UTF_8)
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                // 某些文件系统不支持原子移动，退化为普通替换仍能保证目标内容完整。
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
            }
            // 原子移动后部分文件系统会复用临时文件权限，再设置一次确保目标权限正确。
            restrictPermissions(target)
        } catch (ex: Exception) {
            try {
                Files.deleteIfExists(temp)
            } catch (_: Exception) {
                // 清理临时文件失败不影响原始异常向上抛出。
            }
            throw ex
        }
    }

    /** 在支持 POSIX 文件系统的平台上把文件权限设置为 600（仅属主读写）。 */
    private fun restrictPermissions(path: Path) {
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"))
        } catch (_: Exception) {
            // Windows 等非 POSIX 文件系统不支持 POSIX 权限，安全降级为忽略。
        }
    }
}
