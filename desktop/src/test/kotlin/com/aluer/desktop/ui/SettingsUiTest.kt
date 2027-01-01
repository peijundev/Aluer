package com.aluer.desktop.ui

import com.aluer.desktop.data.StreamState
import com.aluer.desktop.state.AppPage
import com.aluer.desktop.state.ConnectionKind
import com.aluer.desktop.state.ConnectionStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Android Settings 风格导航分组、搜索过滤与连接状态摘要的纯函数测试。 */
class SettingsUiTest {
    @Test
    fun `导航分组覆盖全部页面且每页只出现一次`() {
        val sections = settingsNavSections()
        assertEquals(listOf("运行", "自动化", "安全", "排障", "系统"), sections.map { it.title })
        val groupedPages = sections.flatMap { it.pages }
        assertEquals(AppPage.entries.toSet(), groupedPages.toSet())
        assertEquals(groupedPages.size, groupedPages.distinct().size)
        assertEquals(AppPage.entries.size, groupedPages.size)

        val entryPages = settingsNavEntries().map { it.page }
        assertEquals(AppPage.entries.toSet(), entryPages.toSet())
        assertEquals(entryPages.size, entryPages.distinct().size)
    }

    @Test
    fun `按标题摘要与别名搜索设置项`() {
        assertEquals(12, filterSettingsNav("").size)
        assertEquals(listOf(AppPage.SERVER), filterSettingsNav("motd").map { it.page })
        assertEquals(listOf(AppPage.SERVER), filterSettingsNav("实例").map { it.page }.take(1))
        assertEquals(listOf(AppPage.ACP), filterSettingsNav("claude").map { it.page })
        assertEquals(listOf(AppPage.LOGS), filterSettingsNav("verbose").map { it.page })
        assertEquals(listOf(AppPage.SETTINGS), filterSettingsNav("令牌").map { it.page })
        assertEquals(listOf(AppPage.HOOKS), filterSettingsNav("钩子").map { it.page })
        assertEquals(listOf(AppPage.ABOUT), filterSettingsNav("关于").map { it.page })
        assertEquals(listOf(AppPage.ABOUT), filterSettingsNav("许可证").map { it.page })
        assertEquals(listOf(AppPage.ABOUT), filterSettingsNav("Peijun").map { it.page })
        assertEquals(listOf(AppPage.ABOUT), filterSettingsNav("Uimyora").map { it.page })
        assertEquals(listOf(AppPage.ABOUT), filterSettingsNav("第三方").map { it.page })
        assertTrue(filterSettingsNav("不存在的设置关键字").isEmpty())
    }

    @Test
    fun `系统分组包含设置与关于`() {
        val system = settingsNavSections().first { it.title == "系统" }
        assertEquals(listOf(AppPage.SETTINGS, AppPage.ABOUT), system.pages)
    }

    @Test
    fun `grouped 搜索保持分组顺序并移除空分组`() {
        val grouped = groupSettingsNav(filterSettingsNav("claude"))
        assertEquals(1, grouped.size)
        assertEquals("自动化", grouped.first().first.title)
        assertEquals(listOf(AppPage.ACP), grouped.first().second.map { it.page })
        assertTrue(groupSettingsNav(filterSettingsNav("不存在")).isEmpty())
    }

    @Test
    fun `连接状态摘要优先实时流并覆盖异常`() {
        assertEquals(
            "实时更新" to "success",
            connectionSummary(ConnectionStatus(kind = ConnectionKind.CONNECTED), StreamState.Connected(1L)),
        )
        assertEquals(
            "定时刷新" to "success",
            connectionSummary(ConnectionStatus(kind = ConnectionKind.CONNECTED), StreamState.Disconnected),
        )
        assertEquals(
            "实时连接重试中" to "warning",
            connectionSummary(
                ConnectionStatus(kind = ConnectionKind.CONNECTED),
                StreamState.Reconnecting(2, 2000L, "timeout"),
            ),
        )
        assertEquals(
            "连接中" to "warning",
            connectionSummary(ConnectionStatus(kind = ConnectionKind.CONNECTING), StreamState.Connecting),
        )
        assertEquals(
            "连接异常" to "warning",
            connectionSummary(ConnectionStatus(kind = ConnectionKind.DEGRADED), StreamState.Disconnected),
        )
        assertEquals(
            "未连接" to "critical",
            connectionSummary(ConnectionStatus(kind = ConnectionKind.DISCONNECTED), StreamState.Disconnected),
        )
    }
}
