package com.aluer.desktop.about

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AboutCatalogTest {
    @Test
    fun `catalog and build info are bundled and consistent`() {
        val catalog = AboutRepository.loadCatalog()
        val buildInfo = AboutRepository.loadBuildInfo()

        assertTrue(catalog.categories.isNotEmpty())
        assertTrue(catalog.components.size >= 30)
        assertEquals("6.0.0", buildInfo.appVersion)
        assertEquals("8.14.3", buildInfo.gradleVersion)
        assertEquals("3.2.0", buildInfo.springBootVersion)

        val categoryIds = catalog.categories.map { it.id }.toSet()
        assertEquals(catalog.components.size, catalog.components.map { it.id }.distinct().size)
        catalog.components.forEach { component ->
            assertTrue(component.category in categoryIds, "未知类别: ${component.id}")
            assertTrue(component.version.isNotBlank(), "缺少版本: ${component.id}")
            assertTrue(component.licenseIds.isNotEmpty(), "缺少许可: ${component.id}")
            component.licenseIds.forEach { licenseId ->
                val text = AboutRepository.licenseText(licenseId)
                assertFalse(text.isNullOrBlank(), "缺少许可文本: $licenseId (${component.id})")
            }
            component.icon?.let { icon ->
                assertTrue(AboutRepository.resourceExists(icon), "缺少图标: $icon (${component.id})")
            }
        }

        val grouped = AboutRepository.grouped(catalog)
        assertEquals(catalog.components.size, grouped.sumOf { it.second.size })
        assertEquals(
            catalog.categories.map { it.id },
            grouped.map { it.first.id },
        )
    }

    @Test
    fun `known key components and licenses are present`() {
        val byId = AboutRepository.loadCatalog().components.associateBy { it.id }
        assertEquals("3.2.0", byId.getValue("spring-boot").version)
        assertEquals(listOf("Apache-2.0"), byId.getValue("spring-boot").licenseIds)
        assertEquals("8.14.3", byId.getValue("gradle").version)
        assertEquals(listOf("EPL-1.0", "LGPL-2.1"), byId.getValue("logback").licenseIds)
        assertEquals(listOf("GPL-2.0-with-Classpath-Exception"), byId.getValue("jetbrains-runtime").licenseIds)
        assertEquals("1.9.0", byId.getValue("jbr-api").version)
    }

    @Test
    fun `authors and contacts match the supplied details`() {
        val peijun = AboutAuthors.peijun
        assertEquals("Peijun Zhao", peijun.name)
        assertEquals("PeijunDev", peijun.handle)
        assertEquals("Aluer 维护者", peijun.role)
        assertEquals("UI 和部分逻辑是 AI 蹬出来的，本人不会写", peijun.bio)
        assertEquals("about/peijun.jpg", peijun.avatar)
        assertTrue(AboutRepository.resourceExists(peijun.avatar!!))

        val contacts = peijun.contacts.associateBy { it.id }
        assertEquals("@peijundev", contacts.getValue("github").value)
        assertEquals("https://github.com/peijundev", contacts.getValue("github").uri)
        assertEquals("@ZpjDev", contacts.getValue("telegram").value)
        assertEquals("https://t.me/ZpjDev", contacts.getValue("telegram").uri)
        assertEquals("zpjdev", contacts.getValue("wechat").value)
        assertTrue(contacts.getValue("wechat").copyable)
        assertEquals("zys6913dev@icloud.com", contacts.getValue("email").value)
        assertEquals("mailto:zys6913dev@icloud.com", contacts.getValue("email").uri)

        val uimyora = AboutAuthors.uimyora
        assertEquals("Uimyora", uimyora.name)
        assertEquals("灵感来源", uimyora.role)
        assertEquals("Aluer 计划提出者，初版 Aluer 由他编写", uimyora.bio)
        assertEquals("about/uimyora.jpg", uimyora.avatar)
        assertTrue(AboutRepository.resourceExists(uimyora.avatar!!))
        assertEquals(1, uimyora.contacts.size)
        assertEquals("@insudsobs", uimyora.contacts.single().value)
        assertEquals("https://github.com/insudsobs", uimyora.contacts.single().uri)
    }

    @Test
    fun `all declared icon resources exist for contacts`() {
        AboutAuthors.developers.flatMap { it.contacts }.mapNotNull { it.icon }.forEach { icon ->
            assertTrue(AboutRepository.resourceExists(icon), "缺少联系方式图标: $icon")
        }
    }

    @Test
    fun `supported Minecraft platforms cover Java and Bedrock targets with links`() {
        val java = AboutPlatforms.java.map { it.name }
        assertEquals(
            listOf("Paper", "Purpur", "Folia", "Leaves", "Leaf", "Velocity", "Fabric", "Forge", "NeoForge"),
            java,
        )
        val bedrock = AboutPlatforms.bedrock.map { it.name }
        assertEquals(
            listOf("BDS", "Endstone", "PowerNukkitX", "Endlink", "LeviLamina", "PocketMine-MP"),
            bedrock,
        )
        assertEquals(listOf("Geyser", "Floodgate"), AboutPlatforms.interop.map { it.name })
        AboutPlatforms.all.forEach { platform ->
            assertTrue(platform.url.startsWith("https://"), "平台链接无效: ${platform.id}")
            assertTrue(platform.summary.isNotBlank(), "平台缺少说明: ${platform.id}")
            val icon = platform.icon
            assertFalse(icon.isNullOrBlank(), "平台缺少图标: ${platform.id}")
            assertTrue(AboutRepository.resourceExists(icon!!), "平台图标资源不存在: $icon")
            assertTrue(platform.icon.endsWith(".png"), "平台图标应为 PNG: ${platform.id}")
        }
        assertEquals(
            "https://www.minecraft.net/en-us/download/server/bedrock",
            AboutPlatforms.bedrock.first { it.id == "bds" }.url,
        )
    }

    @Test
    fun `every catalog license has an official reference link`() {
        AboutRepository.loadCatalog().components
            .flatMap { it.licenseIds }
            .distinct()
            .forEach { licenseId ->
                val url = AboutRepository.licenseUrl(licenseId)
                assertFalse(url.isNullOrBlank(), "缺少许可参考链接: $licenseId")
                assertTrue(url!!.startsWith("https://"), "许可链接无效: $licenseId -> $url")
            }
        assertTrue(AboutRepository.PROJECT_URL.startsWith("https://github.com/peijundev/Aluer"))
    }
}
