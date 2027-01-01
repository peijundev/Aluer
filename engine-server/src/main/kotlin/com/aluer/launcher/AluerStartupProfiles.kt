package com.aluer.launcher

import java.awt.GraphicsEnvironment

/** 启动参数与 Spring Profile 解析结果。 */
data class ResolvedStartup(
    /** 需要追加激活的 Spring Profile；为空表示使用外部显式指定的 profile（或无 profile）。 */
    val profiles: List<String>,
    /** 剥离 Aluer 自身 UI 开关后传给 Spring Boot 的参数。 */
    val args: List<String>,
    /** 本次识别的旧 UI 开关（--gui / --cli / --headless / --no-gui），未提供时为 null。 */
    val uiFlag: String? = null,
    /** 是否由 SVC=1 进入无头服务模式。 */
    val serviceMode: Boolean = false,
)

/**
 * Aluer 启动 Profile 解析。
 *
 * 规则：
 * 0. 环境变量 `SVC=1`（兼容 true/on 等真值）直接进入无头服务模式并选择 `server` Profile，
 *    优先于显示环境、TTY、旧 UI 开关与显式 Spring Profile 参数；
 * 1. 非服务模式下，显式指定的 `--spring.profiles.active=...`、`SPRING_PROFILES_ACTIVE` 或
 *    `-Dspring.profiles.active=...` 始终优先，不再自动追加 profile；
 * 2. 环境变量 `GUI=0`（或 `false`/`no`/`off`、`ALUER_GUI=0`）表示明确禁用 GUI，
 *    强制进入 CLI Profile（由 CLI 负责首次初始化）；`ALUER_HEADLESS`/`SERVERGUARD_HEADLESS`
 *    同样禁用 GUI，但按是否有 TTY 在 cli / server 间选择；
 * 3. 兼容旧 UI 开关：`--gui` → desktop；`--cli` → cli；
 *    `--headless`/`--no-gui` → 有控制台 TTY 时为 cli，否则 server；
 * 4. 无开关时：有图形显示环境 → desktop；有 TTY → cli；否则 → server。
 *    无 X11/Wayland 显示环境（`DISPLAY` 与 `WAYLAND_DISPLAY` 均为空）时不会选择 desktop。
 *
 * 该对象保持无 Spring 依赖的纯函数，便于单元测试覆盖所有组合。
 */
object AluerStartupProfiles {
    const val PROFILE_DESKTOP = "desktop"
    const val PROFILE_CLI = "cli"
    const val PROFILE_SERVER = "server"
    const val PROFILE_DEV = "dev"

    private val UI_FLAGS = setOf("--gui", "--cli", "--headless", "--no-gui")

    /** 进程运行时入口：读取真实环境、显示能力与控制台 TTY。 */
    @JvmStatic
    fun resolve(args: Array<String>): ResolvedStartup =
        resolve(
            args = args,
            env = System.getenv(),
            systemProperty = System.getProperty("spring.profiles.active"),
            displayAvailable = isDisplayAvailable(),
            ttyAttached = System.console() != null,
        )

    /** 可测试的全参数版本。 */
    @JvmStatic
    fun resolve(
        args: Array<String>,
        env: Map<String, String>,
        systemProperty: String?,
        displayAvailable: Boolean,
        ttyAttached: Boolean,
    ): ResolvedStartup {
        val uiFlag = args.firstOrNull { it in UI_FLAGS }
        val springArgs = args.filterNot { it in UI_FLAGS }

        if (ServiceModeBootstrap.isEnabled(env)) {
            // 服务模式必须保证无头：移除显式 Spring Profile 参数，由 main 固定为 server Profile。
            val serviceArgs = ArrayList<String>()
            var i = 0
            while (i < springArgs.size) {
                val arg = springArgs[i]
                if (arg.startsWith("--spring.profiles.active")) {
                    if (!arg.contains('=') && i + 1 < springArgs.size) i++
                    i++
                    continue
                }
                serviceArgs.add(arg)
                i++
            }
            return ResolvedStartup(
                profiles = listOf(PROFILE_SERVER),
                args = serviceArgs,
                uiFlag = uiFlag,
                serviceMode = true,
            )
        }

        val explicitProfile = systemProperty?.trim()?.isNotEmpty() == true ||
            env["SPRING_PROFILES_ACTIVE"]?.trim()?.isNotEmpty() == true ||
            springArgs.any { it.startsWith("--spring.profiles.active=") && it.substringAfter('=').isNotBlank() }
        if (explicitProfile) {
            return ResolvedStartup(profiles = emptyList(), args = springArgs, uiFlag = uiFlag)
        }

        val forceHeadless = env["ALUER_HEADLESS"].isTruthy() || env["SERVERGUARD_HEADLESS"].isTruthy()
        // GUI=0（或 ALUER_GUI=0）显式要求 CLI；优先于图形环境探测与 --gui
        val guiDisabled = env["GUI"].isFalsy() || env["ALUER_GUI"].isFalsy()
        val profile = when {
            guiDisabled -> PROFILE_CLI
            forceHeadless -> if (uiFlag == "--gui") {
                if (ttyAttached) PROFILE_CLI else PROFILE_SERVER
            } else if (uiFlag == "--cli" || ttyAttached) PROFILE_CLI else PROFILE_SERVER
            uiFlag == "--gui" -> PROFILE_DESKTOP
            uiFlag == "--cli" -> PROFILE_CLI
            uiFlag == "--headless" || uiFlag == "--no-gui" -> if (ttyAttached) PROFILE_CLI else PROFILE_SERVER
            displayAvailable -> PROFILE_DESKTOP
            ttyAttached -> PROFILE_CLI
            else -> PROFILE_SERVER
        }
        return ResolvedStartup(profiles = listOf(profile), args = springArgs, uiFlag = uiFlag)
    }

    /**
     * 判断参数/环境是否显式激活了 `server` Profile。
     *
     * WHY：显式指定 Profile 时 [resolve] 返回空 profiles（交由 Spring 处理）并保留原始参数，
     * 启动入口需要单独识别 `server` 以决定是否生成/解析 API 令牌。
     */
    @JvmStatic
    fun requestsServerProfile(
        args: Array<String>,
        env: Map<String, String>,
        systemProperty: String?,
    ): Boolean {
        val rawValues = buildList {
            systemProperty?.let { add(it) }
            env["SPRING_PROFILES_ACTIVE"]?.let { add(it) }
            var i = 0
            while (i < args.size) {
                val arg = args[i]
                if (arg.startsWith("--spring.profiles.active=")) {
                    add(arg.substringAfter('='))
                } else if (arg == "--spring.profiles.active" && i + 1 < args.size) {
                    add(args[i + 1])
                    i++
                }
                i++
            }
        }
        return rawValues
            .flatMap { it.split(',') }
            .any { it.trim().equals(PROFILE_SERVER, ignoreCase = true) }
    }

    private fun String?.isTruthy(): Boolean {
        val value = this?.trim()?.lowercase() ?: return false
        return value == "1" || value == "true" || value == "yes" || value == "on"
    }

    private fun String?.isFalsy(): Boolean {
        val value = this?.trim()?.lowercase() ?: return false
        return value == "0" || value == "false" || value == "no" || value == "off"
    }

    private fun isDisplayAvailable(): Boolean {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        if (os.contains("win") || os.contains("mac")) {
            return !runCatching { GraphicsEnvironment.isHeadless() }.getOrDefault(true)
        }
        // Linux/BSD 下没有 X11（DISPLAY）或 Wayland（WAYLAND_DISPLAY）显示环境时视为无 GUI
        if (System.getenv("DISPLAY").isNullOrBlank() && System.getenv("WAYLAND_DISPLAY").isNullOrBlank()) {
            return false
        }
        return !runCatching { GraphicsEnvironment.isHeadless() }.getOrDefault(true)
    }
}
