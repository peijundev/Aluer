package com.aluer.desktop.cli

/**
 * 桌面客户端命令行参数模型。
 *
 * WHY：桌面端既要支持连接远程引擎，也要支持在管理员本机一键拉起内嵌引擎。
 * 把命令行解析从窗口启动代码中拆成纯函数，既便于在无图形环境里做单元测试，
 * 也保证 `--engine-url`、`--token`、`--embedded`、`--engine-jar`、`--port`
 * 这组对外契约只有一处解析逻辑，避免入口与设置面板各自解释参数导致行为漂移。
 *
 * 所有字段均可空，表示“用户本次没有覆盖该配置”，未覆盖项沿用
 * `<Aluer目录>/data/desktop-settings.json` 中持久化的值。
 */
data class LaunchArgs(
    /** 引擎 HTTP 基地址，例如 `http://127.0.0.1:8080`。 */
    val engineUrl: String? = null,
    /** 可选 Bearer 令牌；仅在内存与设置文件中使用，绝不写入日志。 */
    val token: String? = null,
    /** 是否以内嵌子进程方式启动引擎。 */
    val embedded: Boolean = false,
    /** serverguard.jar 路径覆盖值。 */
    val engineJar: String? = null,
    /** 内嵌引擎监听端口覆盖值；0 表示由客户端自动探测空闲端口。 */
    val port: Int? = null,
    /** 启动模式覆盖：LOCAL 启动本地 Spring 终端 + GUI；REMOTE 仅连接远程引擎。 */
    val launchMode: String? = null,
    /** 是否以 DEBUG/VERBOSE 日志级别启动本地引擎。 */
    val verbose: Boolean = false,
    /** Agent 插件 JAR 路径覆盖值（本地自托管初始化使用）。 */
    val agentJar: String? = null,
) {
    companion object {
        /** 命令行帮助文本，供解析错误与 `--help` 共用。 */
        const val USAGE: String =
            "用法: aluer-desktop [--local | --remote] [--engine-url <url>] [--token <token>] [--embedded] " +
                "[--engine-jar <path>] [--agent-jar <path>] [--port <port>] [--verbose]"

        /**
         * 解析命令行参数。
         *
         * 支持 `--key value` 与 `--key=value` 两种写法，便于脚本与 IDE 运行配置调用。
         * 未知参数、缺失参数值、非法端口都会抛 [IllegalArgumentException]，
         * 让入口程序立即给出明确提示，而不是静默忽略导致连错引擎。
         */
        fun parse(args: Array<String>): LaunchArgs {
            var result = LaunchArgs()
            var index = 0
            while (index < args.size) {
                val raw = args[index]
                if (raw.isBlank()) {
                    index++
                    continue
                }
                val (flag, inlineValue) = splitFlag(raw)
                when (flag) {
                    "--help", "-h" -> throw IllegalArgumentException(USAGE)
                    "--embedded" -> {
                        // 布尔开关不消费下一个参数；如果需要显式赋值也接受 --embedded=true/false。
                        val enabled = parseBooleanFlag(flag, inlineValue, default = true)
                        result = result.copy(embedded = enabled, launchMode = if (enabled) "LOCAL" else result.launchMode)
                        index++
                    }
                    "--local" -> {
                        result = result.copy(launchMode = "LOCAL", embedded = true)
                        index++
                    }
                    "--remote" -> {
                        result = result.copy(launchMode = "REMOTE", embedded = false)
                        index++
                    }
                    "--verbose" -> {
                        result = result.copy(verbose = parseBooleanFlag(flag, inlineValue, default = true))
                        index++
                    }
                    "--agent-jar" -> {
                        val (value, next) = requireValue(flag, inlineValue, args, index)
                        if (value.isBlank()) throw IllegalArgumentException("--agent-jar 不能为空")
                        result = result.copy(agentJar = value)
                        index = next
                    }
                    "--engine-url" -> {
                        val (value, next) = requireValue(flag, inlineValue, args, index)
                        result = result.copy(engineUrl = normalizeUrl(value, flag))
                        index = next
                    }
                    "--token" -> {
                        val (value, next) = requireValue(flag, inlineValue, args, index)
                        // 允许 `--token ""` 显式清空已保存令牌。
                        result = result.copy(token = value)
                        index = next
                    }
                    "--engine-jar" -> {
                        val (value, next) = requireValue(flag, inlineValue, args, index)
                        if (value.isBlank()) throw IllegalArgumentException("--engine-jar 不能为空")
                        result = result.copy(engineJar = value)
                        index = next
                    }
                    "--port" -> {
                        val (value, next) = requireValue(flag, inlineValue, args, index)
                        val parsed = value.toIntOrNull()
                            ?: throw IllegalArgumentException("--port 必须是整数: $value")
                        if (parsed !in 0..65535) {
                            throw IllegalArgumentException("--port 必须在 0–65535 之间: $parsed")
                        }
                        result = result.copy(port = parsed)
                        index = next
                    }
                    else -> throw IllegalArgumentException("未知参数: $raw\n$USAGE")
                }
            }
            return result
        }

        /** 解析布尔开关：无内联值或空/true/1/yes 为 true，false/0/no 为 false。 */
        private fun parseBooleanFlag(flag: String, inlineValue: String?, default: Boolean): Boolean =
            when (inlineValue?.lowercase()) {
                null, "" -> default
                "true", "1", "yes" -> true
                "false", "0", "no" -> false
                else -> throw IllegalArgumentException("$flag 只接受 true/false: $inlineValue")
            }

        /**
         * 拆分 `--flag=value`；没有等号时 inlineValue 为 null。
         * 仅对以 `--` 开头的参数按等号拆分，避免误切 `--token` 之后可能包含等号的令牌值。
         */
        private fun splitFlag(raw: String): Pair<String, String?> {
            if (!raw.startsWith("--")) return raw to null
            val eq = raw.indexOf('=')
            return if (eq >= 0) raw.substring(0, eq) to raw.substring(eq + 1) else raw to null
        }

        /** 读取参数值，既支持同一个 argv 项里的 `=value`，也支持下一项。 */
        private fun requireValue(
            flag: String,
            inlineValue: String?,
            args: Array<String>,
            index: Int,
        ): Pair<String, Int> {
            if (inlineValue != null) return inlineValue to index + 1
            if (index + 1 >= args.size) throw IllegalArgumentException("$flag 缺少参数值")
            return args[index + 1] to index + 2
        }

        /** 规范化引擎地址并做最基本的协议校验，避免把明显错误的 URL 写入设置。 */
        private fun normalizeUrl(value: String, flag: String): String {
            val trimmed = value.trim().trimEnd('/')
            if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
                throw IllegalArgumentException("$flag 必须以 http:// 或 https:// 开头: $value")
            }
            return trimmed
        }
    }
}
