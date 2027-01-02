package com.aluer.desktop.about

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class AboutCategory(
    val id: String,
    val title: String,
    val description: String = "",
)

@Serializable
data class AboutComponent(
    val id: String,
    val name: String,
    val category: String,
    val summary: String = "",
    val homepage: String? = null,
    val version: String = "",
    val licenseIds: List<String> = emptyList(),
    val icon: String? = null,
    val notice: String? = null,
    val artifacts: List<String> = emptyList(),
)

@Serializable
data class AboutCatalog(
    val categories: List<AboutCategory> = emptyList(),
    val components: List<AboutComponent> = emptyList(),
)

@Serializable
data class AboutBuildInfo(
    val appVersion: String = "",
    val gradleVersion: String = "",
    val springBootVersion: String = "",
    val kotlinVersion: String = "",
    val composeVersion: String = "",
)

/** 关于页上的一个联系方式；有 uri 时点击打开链接，否则可复制文本。 */
data class AboutContact(
    val id: String,
    val label: String,
    val value: String,
    val icon: String? = null,
    val uri: String? = null,
    val copyable: Boolean = false,
)

/** 开发者资料：头像为空时界面显示首字母圆徽；联系方式为空时不展示占位链接。 */
data class AboutDeveloper(
    val id: String,
    val name: String,
    val handle: String? = null,
    val role: String = "",
    val bio: String = "",
    val avatar: String? = null,
    val contacts: List<AboutContact> = emptyList(),
)

object AboutAuthors {
    val peijun = AboutDeveloper(
        id = "peijun",
        name = "Peijun Zhao",
        handle = "PeijunDev",
        role = "Aluer 维护者",
        bio = "UI 和部分逻辑是 AI 蹬出来的，本人不会写",
        avatar = "about/peijun.jpg",
        contacts = listOf(
            AboutContact(
                id = "github",
                label = "GitHub",
                value = "@peijundev",
                icon = "about/icons/contacts/github.png",
                uri = "https://github.com/peijundev",
            ),
            AboutContact(
                id = "telegram",
                label = "Telegram",
                value = "@ZpjDev",
                icon = "about/icons/contacts/telegram.png",
                uri = "https://t.me/ZpjDev",
            ),
            AboutContact(
                id = "wechat",
                label = "微信",
                value = "zpjdev",
                icon = "about/icons/contacts/wechat.png",
                copyable = true,
            ),
            AboutContact(
                id = "email",
                label = "邮箱",
                value = "zys6913dev@icloud.com",
                uri = "mailto:zys6913dev@icloud.com",
            ),
        ),
    )

    val uimyora = AboutDeveloper(
        id = "uimyora",
        name = "Uimyora",
        handle = "insudsobs",
        role = "灵感来源",
        bio = "Aluer 计划提出者，初版 Aluer 由他编写",
        avatar = "about/uimyora.jpg",
        contacts = listOf(
            AboutContact(
                id = "github",
                label = "GitHub",
                value = "@insudsobs",
                icon = "about/icons/contacts/github.png",
                uri = "https://github.com/insudsobs",
            ),
        ),
    )

    val developers: List<AboutDeveloper> = listOf(peijun, uimyora)
}

/** 已支持的 Minecraft 服务端 / 代理平台；链接尽量指向官方站点或上游项目页。 */
data class AboutPlatform(
    val id: String,
    val name: String,
    val edition: String,
    val summary: String,
    val url: String,
    val icon: String? = null,
)

object AboutPlatforms {
    const val JAVA_EDITION = "Java Edition"
    const val BEDROCK_EDITION = "Bedrock Edition"

    val java: List<AboutPlatform> = listOf(
        AboutPlatform(
            "paper", "Paper", JAVA_EDITION,
            "高性能 Paper 服务端", "https://papermc.io/software/paper/", icon = "about/icons/paper.png",
        ),
        AboutPlatform(
            "purpur", "Purpur", JAVA_EDITION,
            "Paper 分支，提供更多可配置玩法", "https://purpurmc.org/", icon = "about/icons/purpur.png",
        ),
        AboutPlatform(
            "folia", "Folia", JAVA_EDITION,
            "Paper 区域线程服务端", "https://papermc.io/software/folia/", icon = "about/icons/folia.png",
        ),
        AboutPlatform(
            "leaves", "Leaves", JAVA_EDITION,
            "LeavesMC 维护的 Paper 分支", "https://leavesmc.org/", icon = "about/icons/leaves.png",
        ),
        AboutPlatform(
            "leaf", "Leaf", JAVA_EDITION,
            "注重性能优化的 Paper 分支", "https://github.com/Winds-Studio/Leaf", icon = "about/icons/leaf.png",
        ),
        AboutPlatform(
            "velocity", "Velocity", JAVA_EDITION,
            "现代跨服代理入口", "https://papermc.io/software/velocity/",
            icon = "about/icons/velocity.png",
        ),
        AboutPlatform(
            "fabric", "Fabric", JAVA_EDITION,
            "轻量模组服务端与加载器", "https://fabricmc.net/", icon = "about/icons/fabric.png",
        ),
        AboutPlatform(
            "forge", "Forge", JAVA_EDITION,
            "Minecraft Forge 模组服务端", "https://files.minecraftforge.net/", icon = "about/icons/forge.png",
        ),
        AboutPlatform(
            "neoforge", "NeoForge", JAVA_EDITION,
            "NeoForge 模组服务端", "https://neoforged.net/", icon = "about/icons/neoforge.png",
        ),
    )

    val bedrock: List<AboutPlatform> = listOf(
        AboutPlatform(
            "bds", "BDS", BEDROCK_EDITION,
            "官方 Bedrock Dedicated Server", "https://www.minecraft.net/en-us/download/server/bedrock", icon = "about/icons/bds.png",
        ),
        AboutPlatform(
            "endstone", "Endstone", BEDROCK_EDITION,
            "支持 Python 插件的基岩版服务端", "https://endstone.dev/", icon = "about/icons/endstone.png",
        ),
        AboutPlatform(
            "nukkit", "PowerNukkitX", BEDROCK_EDITION,
            "基于 PowerNukkitX 的 Java 插件服务端", "https://github.com/PowerNukkitX/PowerNukkitX", icon = "about/icons/nukkit.png",
        ),
        AboutPlatform(
            "endlink", "Endlink", BEDROCK_EDITION,
            "基岩版跨服代理", "https://github.com/luibara2/endlink", icon = "about/icons/endlink.png",
        ),
        AboutPlatform(
            "levilamina", "LeviLamina", BEDROCK_EDITION,
            "支持 Mods 的 BDS 加载器", "https://github.com/LiteLDev/LeviLamina", icon = "about/icons/levilamina.png",
        ),
        AboutPlatform(
            "pocketmine", "PocketMine-MP", BEDROCK_EDITION,
            "PHP 基岩版服务端（已归档 EOL）", "https://pmmp.io/", icon = "about/icons/pocketmine.png",
        ),
    )

    val all: List<AboutPlatform> = java + bedrock

    /** 基岩版与 Java 版的互通组件（非独立服务端平台）。 */
    val interop: List<AboutPlatform> = listOf(
        AboutPlatform(
            "geyser", "Geyser", "基岩版互通",
            "让基岩版客户端连接 Java 版服务端", "https://geysermc.org/", icon = "about/icons/geyser.png",
        ),
        AboutPlatform(
            "floodgate", "Floodgate", "基岩版互通",
            "Geyser 的基岩版账号认证组件", "https://geysermc.org/download#floodgate", icon = "about/icons/floodgate.png",
        ),
    )
}

object AboutRepository {
    const val CATALOG_RESOURCE = "about/catalog.json"
    const val BUILD_INFO_RESOURCE = "about/build-info.json"
    const val PROJECT_URL = "https://github.com/peijundev/Aluer"
    const val ISSUES_URL = "https://github.com/peijundev/Aluer/issues"

    private val licenseUrls = mapOf(
        "Apache-2.0" to "https://www.apache.org/licenses/LICENSE-2.0",
        "MIT" to "https://opensource.org/license/mit",
        "BSD-2-Clause" to "https://opensource.org/license/bsd-2-clause",
        "BSD-3-Clause" to "https://opensource.org/license/bsd-3-clause",
        "EPL-1.0" to "https://www.eclipse.org/legal/epl-v10.html",
        "EPL-2.0" to "https://www.eclipse.org/legal/epl-2.0/",
        "LGPL-2.1" to "https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html",
        "CDDL-1.0" to "https://opensource.org/licenses/CDDL-1.0",
        "CDDL-1.1" to "https://opensource.org/licenses/CDDL-1.1",
        "EDL-1.0" to "https://www.eclipse.org/org/documents/edl-v10.php",
        "CC0-1.0" to "https://creativecommons.org/publicdomain/zero/1.0/",
        "ISC" to "https://opensource.org/license/isc",
        "GPL-3.0" to "https://www.gnu.org/licenses/gpl-3.0.html",
        "GPL-2.0-with-Classpath-Exception" to "https://openjdk.org/legal/gplv2+ce.html",
    )

    private val json = Json { ignoreUnknownKeys = true }

    private val fullLicenseNames = mapOf(
        "Apache-2.0" to "Apache License 2.0",
        "MIT" to "MIT License",
        "BSD-2-Clause" to "BSD 2-Clause License",
        "BSD-3-Clause" to "BSD 3-Clause License",
        "EPL-1.0" to "Eclipse Public License 1.0",
        "EPL-2.0" to "Eclipse Public License 2.0",
        "LGPL-2.1" to "GNU Lesser General Public License 2.1",
        "CDDL-1.0" to "Common Development and Distribution License 1.0",
        "CDDL-1.1" to "Common Development and Distribution License 1.1",
        "EDL-1.0" to "Eclipse Distribution License 1.0",
        "CC0-1.0" to "Creative Commons Zero 1.0",
        "ISC" to "ISC License",
        "GPL-3.0" to "GNU General Public License 3.0",
        "GPL-2.0-with-Classpath-Exception" to "GPL 2.0 + Classpath Exception",
    )

    private val shortLicenseNames = mapOf(
        "GPL-2.0-with-Classpath-Exception" to "GPLv2+CE",
    )

    fun loadCatalog(): AboutCatalog =
        readResource(CATALOG_RESOURCE)
            ?.let { runCatching { json.decodeFromString<AboutCatalog>(it) }.getOrNull() }
            ?: AboutCatalog()

    fun loadBuildInfo(): AboutBuildInfo =
        readResource(BUILD_INFO_RESOURCE)
            ?.let { runCatching { json.decodeFromString<AboutBuildInfo>(it) }.getOrNull() }
            ?: AboutBuildInfo()

    fun licenseName(id: String): String = fullLicenseNames[id] ?: id

    fun shortLicenseName(id: String): String = shortLicenseNames[id] ?: id

    fun licenseUrl(id: String): String? = licenseUrls[id]

    fun licenseText(id: String): String? =
        readResource("about/licenses/${id.lowercase()}.txt")

    fun resourceExists(path: String): Boolean =
        AboutRepository::class.java.classLoader?.getResource(path) != null

    fun grouped(catalog: AboutCatalog): List<Pair<AboutCategory, List<AboutComponent>>> {
        val byCategory = catalog.components.groupBy { it.category }
        return catalog.categories.mapNotNull { category ->
            val components = byCategory[category.id].orEmpty()
            if (components.isEmpty()) null else category to components
        }
    }

    private fun readResource(path: String): String? =
        AboutRepository::class.java.classLoader?.getResourceAsStream(path)?.use { stream ->
            stream.bufferedReader(Charsets.UTF_8).readText()
        }
}
