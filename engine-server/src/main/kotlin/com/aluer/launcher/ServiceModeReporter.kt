package com.aluer.launcher

import com.aluer.config.ServerGuardConfig
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.web.context.WebServerApplicationContext
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Profile
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

/** 服务模式远程连接材料。 */
data class ServiceModeMaterials(
    val engineUrl: String,
    val localUrl: String,
    val port: Int,
    val token: String,
    val tokenSource: String,
    val warnings: List<String> = emptyList(),
)

/**
 * `SVC=1` 服务模式启动完成后的远程连接材料输出。
 *
 * <p>只输出到标准输出与不含令牌的摘要日志，供 systemd/journald 或容器日志查看；
 * 令牌本身来自环境变量、配置文件或 `data/state/service-token` 持久化文件。</p>
 */
@Component
@Profile(AluerProfiles.SERVER)
@Order(Ordered.LOWEST_PRECEDENCE)
class ServiceModeReporter(
    private val config: ServerGuardConfig,
    private val applicationContext: ApplicationContext,
    private val environment: Environment,
) : ApplicationRunner {
    private val logger = LoggerFactory.getLogger(ServiceModeReporter::class.java)

    override fun run(args: ApplicationArguments) {
        // server Profile 均输出连接材料（含显式 --spring.profiles.active=server，不再仅限 SVC=1）
        val token = config.dashboard.apiToken.trim()
        if (token.isEmpty()) {
            logger.warn("server Profile 未配置 API 令牌，/api/** 将不校验认证；请配置 SERVERGUARD_API_TOKEN 后重启")
            return
        }
        val port = resolvePort()
        val bindAddress = environment.getProperty("server.address").orEmpty().trim()
        val tokenSource = System.getProperty(ServiceModeBootstrap.TOKEN_SOURCE_PROPERTY).orEmpty().trim()
        val materials = buildMaterials(
            port = port,
            bindAddress = bindAddress,
            token = token,
            tokenSource = tokenSource,
            lanHosts = discoverLanHosts(),
        )
        println(formatMaterials(materials))
        val remoteReachable = !materials.engineUrl.startsWith("http://127.0.0.1") &&
            !materials.engineUrl.startsWith("http://localhost")
        logger.info(
            "Aluer 服务模式已就绪：端口 {}，远程可达={}（完整连接材料与令牌见标准输出）",
            port,
            remoteReachable,
        )
    }

    private fun resolvePort(): Int {
        val webPort = (applicationContext as? WebServerApplicationContext)?.webServer?.port
        if (webPort != null && webPort > 0) return webPort
        return environment.getProperty("local.server.port")?.toIntOrNull()?.takeIf { it > 0 }
            ?: environment.getProperty("server.port")?.toIntOrNull()?.takeIf { it > 0 }
            ?: 8080
    }

    companion object {
        @JvmStatic
        fun buildMaterials(
            port: Int,
            bindAddress: String,
            token: String,
            tokenSource: String,
            lanHosts: List<String>,
        ): ServiceModeMaterials {
            val warnings = ArrayList<String>()
            val normalizedBind = bindAddress.trim()
            val wildcard = normalizedBind.isEmpty() || normalizedBind == "0.0.0.0" || normalizedBind == "::" || normalizedBind == "[::]"
            val loopbackBind = normalizedBind.equals("127.0.0.1", true) ||
                normalizedBind.equals("localhost", true) ||
                normalizedBind.equals("::1", true) ||
                normalizedBind.equals("[::1]", true)
            val hosts = when {
                loopbackBind -> {
                    warnings += "当前仅监听回环地址 ${formatHost(normalizedBind)}：其他机器无法连接；请设置 server.address=0.0.0.0 或环境变量 SERVER_ADDRESS=0.0.0.0"
                    listOf("127.0.0.1")
                }
                wildcard -> {
                    val reachable = lanHosts.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                    if (reachable.isEmpty()) {
                        warnings += "未检测到可用局域网 IPv4 地址；请确认网络接口正常，并使用本机 IP 地址替换回环地址"
                        listOf("127.0.0.1")
                    } else {
                        reachable
                    }
                }
                else -> listOf(normalizedBind.removePrefix("[").removeSuffix("]"))
            }
            if (token.isBlank()) {
                warnings += "未解析到 API 访问令牌：请检查 SERVERGUARD_API_TOKEN 或 data/state/service-token"
            }
            val primary = hosts.firstOrNull() ?: "127.0.0.1"
            return ServiceModeMaterials(
                engineUrl = "http://${formatHost(primary)}:$port",
                localUrl = "http://127.0.0.1:$port",
                port = port,
                token = token,
                tokenSource = tokenSource.ifBlank { "未提供" },
                warnings = warnings,
            )
        }

        @JvmStatic
        fun formatMaterials(materials: ServiceModeMaterials): String = buildString {
            appendLine()
            appendLine("================================================================")
            appendLine("  Aluer 服务模式已启动（SVC=1）")
            appendLine("================================================================")
            appendLine("在另一台机器打开 Aluer 桌面端，进入“连接已有引擎”，填写以下材料：")
            appendLine()
            appendLine("远程引擎地址:")
            appendLine("  ${materials.engineUrl}")
            if (materials.engineUrl != materials.localUrl) {
                appendLine("本机回环地址（仅本机可用）:")
                appendLine("  ${materials.localUrl}")
            }
            appendLine()
            appendLine("访问令牌:")
            appendLine("  ${materials.token}")
            appendLine("令牌来源: ${materials.tokenSource}")
            appendLine()
            appendLine("连接步骤:")
            appendLine("  1. 确认防火墙放行 TCP ${materials.port}")
            appendLine("  2. 另一台机器启动 Aluer 桌面端，选择“连接已有引擎”")
            appendLine("  3. 填写上面的引擎地址与访问令牌，即可远程初始化和管理服务端")
            appendLine()
            appendLine("安全提示: 访问令牌等同管理员权限，请仅通过可信网络使用，不要公开泄露。")
            if (materials.warnings.isNotEmpty()) {
                appendLine()
                appendLine("注意:")
                materials.warnings.forEach { appendLine("  - $it") }
            }
            appendLine("================================================================")
        }.trimEnd()

        private fun formatHost(host: String): String {
            val trimmed = host.trim().removePrefix("[").removeSuffix("]")
            return if (trimmed.contains(':')) "[$trimmed]" else trimmed
        }

        private fun discoverLanHosts(): List<String> {
            return runCatching {
                val result = ArrayList<String>()
                val interfaces = NetworkInterface.getNetworkInterfaces()?.let(Collections::list).orEmpty()
                for (nif in interfaces) {
                    if (!nif.isUp || nif.isLoopback) continue
                    for (address in Collections.list(nif.inetAddresses)) {
                        if (address !is Inet4Address) continue
                        if (address.isLoopbackAddress || address.isLinkLocalAddress) continue
                        address.hostAddress?.let(result::add)
                    }
                }
                result.distinct()
            }.getOrDefault(emptyList())
        }
    }
}
