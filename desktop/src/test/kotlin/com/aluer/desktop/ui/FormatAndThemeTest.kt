package com.aluer.desktop.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 展示格式化与阈值判定纯函数测试。 */
class FormatTest {
    @Test
    fun `decimal 处理小数位与非法数值`() {
        assertEquals("72.4", Format.decimal(72.44, 1))
        assertEquals("72.45", Format.decimal(72.446, 2))
        assertEquals("5", Format.decimal(5.0, 0))
        assertEquals("-", Format.decimal(Double.NaN))
        assertEquals("-", Format.decimal(Double.POSITIVE_INFINITY))
        assertEquals("19.95", Format.tps(19.947))
    }

    @Test
    fun `百分比与分值裁剪`() {
        assertEquals("72.4%", Format.percent(72.44))
        assertEquals("100%", Format.score(150))
        assertEquals("0%", Format.score(-8))
        assertEquals("45%", Format.score(45))
    }

    @Test
    fun `耗时格式化覆盖毫秒秒与分钟`() {
        assertEquals("-", Format.durationMs(-5))
        assertEquals("850 ms", Format.durationMs(850))
        assertEquals("1.5 s", Format.durationMs(1_500))
        assertEquals("1 分 5 秒", Format.durationMs(65_000))
    }

    @Test
    fun `运行时长格式化`() {
        assertEquals("0 秒", Format.durationSeconds(0))
        assertEquals("0 秒", Format.durationSeconds(-10))
        assertEquals("45秒", Format.durationSeconds(45))
        assertEquals("1分 5秒", Format.durationSeconds(65))
        assertEquals("1小时 1分 1秒", Format.durationSeconds(3_661))
        assertEquals("1天 1小时 1分 1秒", Format.durationSeconds(90_061))
        assertEquals("2天 0小时 0分 0秒", Format.durationSeconds(172_800))
    }

    @Test
    fun `epoch 时间与审计时间字符串归一化`() {
        assertEquals("-", Format.timestamp(null))
        assertEquals("-", Format.timestamp(0))
        assertEquals("-", Format.timestamp(-1))
        val formatted = Format.timestamp(1_700_000_000_000)
        assertTrue(Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}""").matches(formatted))
        assertEquals("2026-12-27 19:00:00", Format.auditTimestamp("2026-12-27T19:00:00.123"))
        assertEquals("2026-12-27 19:00:00", Format.auditTimestamp("2026-12-27T19:00"))
        assertEquals(Format.timestamp(1_700_000_000_000), Format.auditTimestamp("1700000000000"))
        assertEquals("-", Format.auditTimestamp("  "))
        assertEquals("not-a-time", Format.auditTimestamp("not-a-time"))
    }

    @Test
    fun `相对时间按区间显示`() {
        val now = 1_700_000_000_000L
        assertEquals("-", Format.relativeTime(null, now))
        assertEquals("-", Format.relativeTime(0, now))
        assertEquals("刚刚", Format.relativeTime(now - 400, now))
        assertEquals("刚刚", Format.relativeTime(now + 5_000, now))
        assertEquals("5 秒前", Format.relativeTime(now - 5_000, now))
        assertEquals("2 分钟前", Format.relativeTime(now - 120_000, now))
        assertEquals("2 小时前", Format.relativeTime(now - 7_200_000, now))
        assertEquals("2 天前", Format.relativeTime(now - 2 * 86_400_000L, now))
        assertEquals(Format.timestamp(now - 40 * 86_400_000L), Format.relativeTime(now - 40 * 86_400_000L, now))
    }

    @Test
    fun `truncate 清理换行并追加省略号`() {
        assertEquals("hello world", Format.truncate("hello\r\nworld", 20))
        assertEquals("abcdef", Format.truncate("abcdef", 6))
        assertEquals("abcde…", Format.truncate("abcdefg", 6))
        assertEquals("", Format.truncate("   ", 5))
    }

    @Test
    fun `compactDouble 去掉无意义尾零`() {
        assertEquals("0.88", Format.compactDouble(0.88))
        assertEquals("1", Format.compactDouble(1.0))
        assertEquals("0.123", Format.compactDouble(0.12345))
        assertEquals("0", Format.compactDouble(Double.NaN))
    }

    @Test
    fun `指标严重度阈值`() {
        assertEquals("success", Format.tpsSeverity(18.0))
        assertEquals("warning", Format.tpsSeverity(17.99))
        assertEquals("warning", Format.tpsSeverity(15.0))
        assertEquals("critical", Format.tpsSeverity(14.99))
        assertEquals("success", Format.cpuSeverity(69.9))
        assertEquals("warning", Format.cpuSeverity(70.0))
        assertEquals("critical", Format.cpuSeverity(85.0))
        assertEquals("success", Format.memorySeverity(74.9))
        assertEquals("warning", Format.memorySeverity(75.0))
        assertEquals("critical", Format.memorySeverity(85.0))
        assertEquals("success", Format.riskSeverity(34))
        assertEquals("warning", Format.riskSeverity(35))
        assertEquals("critical", Format.riskSeverity(65))
    }

    @Test
    fun `状态与分类严重度映射`() {
        assertEquals("success", Format.threatSeverity("LOW"))
        assertEquals("warning", Format.threatSeverity("medium"))
        assertEquals("critical", Format.threatSeverity(" high "))
        assertEquals("unknown", Format.threatSeverity(""))
        assertEquals("success", Format.statusSeverity("UP"))
        assertEquals("warning", Format.statusSeverity("DEGRADED"))
        assertEquals("critical", Format.statusSeverity("DOWN"))
        assertEquals("unknown", Format.statusSeverity("UNKNOWN"))
        assertEquals("warning", Format.agentStatusSeverity("OFFLINE"))
        assertEquals("critical", Format.agentStatusSeverity("ERROR"))
        assertEquals("success", Format.agentStatusSeverity("ONLINE"))
        assertEquals("critical", Format.shieldModeSeverity("shelter"))
        assertEquals("warning", Format.shieldModeSeverity("MIRAGE"))
        assertEquals("success", Format.shieldModeSeverity("RECOVERY"))
        assertEquals("info", Format.shieldModeSeverity("FORTIFY"))
        assertEquals("critical", Format.auditCategorySeverity("SECURITY_ALERT"))
        assertEquals("warning", Format.auditCategorySeverity("ALUER_MIRAGE_SHIELD"))
        assertEquals("info", Format.auditCategorySeverity("PLAYER_LOGIN"))
        assertEquals("success", Format.auditCategorySeverity("HOOK_SAVED"))
        assertEquals("unknown", Format.auditCategorySeverity("MISC"))
    }
}

/** Material 3 设计令牌映射到 Theme 的断言。 */
class ThemeTest {
    @Test
    fun `深浅色 ColorScheme 映射设计令牌`() {
        val dark = aluerColorScheme(true)
        assertEquals(Color(0xFFA6C8FF), dark.primary)
        assertEquals(Color(0xFF00315F), dark.onPrimary)
        assertEquals(Color(0xFF004784), dark.primaryContainer)
        assertEquals(Color(0xFF111318), dark.surface)
        assertEquals(Color(0xFFE2E2E9), dark.onSurface)
        assertEquals(Color(0xFF1D2024), dark.surfaceContainer)
        assertEquals(Color(0xFF282A2F), dark.surfaceContainerHigh)
        assertEquals(Color(0xFF33353A), dark.surfaceContainerHighest)
        assertEquals(Color(0xFFFFB4AB), dark.error)
        assertEquals(Color(0xFF8D9199), dark.outline)
        assertEquals(Color(0xFF43474E), dark.outlineVariant)

        val light = aluerColorScheme(false)
        assertEquals(Color(0xFF0061A4), light.primary)
        assertEquals(Color(0xFFFFFFFF), light.onPrimary)
        assertEquals(Color(0xFFD1E4FF), light.primaryContainer)
        assertEquals(Color(0xFFF8F9FF), light.surface)
        assertEquals(Color(0xFF191C20), light.onSurface)
        assertEquals(Color(0xFFECEDF4), light.surfaceContainer)
        assertEquals(Color(0xFFE6E8EF), light.surfaceContainerHigh)
        assertEquals(Color(0xFFE0E2E9), light.surfaceContainerHighest)
        assertEquals(Color(0xFFBA1A1A), light.error)
        assertEquals(Color(0xFF73777F), light.outline)
        assertEquals(Color(0xFFC3C6CF), light.outlineVariant)
        assertNotEquals(dark.primary, light.primary)
    }

    @Test
    fun `语义色按主题切换并回退 unknown`() {
        val dark = aluerSemanticColors(true)
        assertEquals(Color(0xFF9ECAFF), dark.info)
        assertEquals(Color(0xFF7BD88F), dark.success)
        assertEquals(Color(0xFFFFD27D), dark.warning)
        assertEquals(Color(0xFFFFB4AB), dark.critical)
        assertEquals(Color(0xFFC3C6CF), dark.unknown)

        val light = aluerSemanticColors(false)
        assertEquals(Color(0xFF0061A4), light.info)
        assertEquals(Color(0xFF146C2E), light.success)
        assertEquals(Color(0xFF8A5100), light.warning)
        assertEquals(Color(0xFFBA1A1A), light.critical)
        assertEquals(Color(0xFF5F6368), light.unknown)

        assertEquals(dark.critical, dark.colorFor("CRITICAL"))
        assertEquals(dark.success, dark.colorFor("ok"))
        assertEquals(dark.warning, dark.colorFor("degraded"))
        assertEquals(dark.unknown, dark.colorFor("something-new"))
    }

    @Test
    fun `间距密度形状与字阶令牌`() {
        assertEquals(4.dp, AluerSpacing.xs)
        assertEquals(24.dp, AluerSpacing.xl)
        assertEquals(48.dp, AluerSpacing.xxxl)
        assertEquals(56.dp, AluerDensity.comfortableRowHeight)
        assertEquals(40.dp, AluerDensity.compactRowHeight)
        assertEquals(88.dp, AluerDensity.navigationRailWidth)
        assertEquals(64.dp, AluerDensity.topBarHeight)
        // Android 设置平板双栏令牌
        assertEquals(320.dp, AluerDensity.settingsPaneWidth)
        assertEquals(280.dp, AluerDensity.settingsPaneMinWidth)
        assertEquals(1120.dp, AluerDensity.settingsContentMaxWidth)
        assertEquals(64.dp, AluerDensity.settingsRowHeight)
        assertEquals(40.dp, AluerDensity.settingsIconSize)
        assertEquals(16.dp, AluerSpacing.lg)

        assertEquals(57.sp, AluerTypography.displayLarge.fontSize)
        assertEquals(64.sp, AluerTypography.displayLarge.lineHeight)
        assertEquals(22.sp, AluerTypography.titleLarge.fontSize)
        assertEquals(FontWeight.Medium, AluerTypography.titleLarge.fontWeight)
        assertEquals(14.sp, AluerTypography.bodyMedium.fontSize)
        assertEquals(20.sp, AluerTypography.bodyMedium.lineHeight)
        assertEquals(11.sp, AluerTypography.labelSmall.fontSize)
        assertEquals(16.sp, AluerTypography.labelSmall.lineHeight)
    }

    @Test
    fun `设计令牌十六进制值与 material3 json 一致`() {
        assertEquals(Color(0xFF0061A4), AluerTokens.Light.primary)
        assertEquals(Color(0xFF006A6A), AluerTokens.Light.tertiary)
        assertEquals(Color(0xFF9CF0F0), AluerTokens.Light.tertiaryContainer)
        assertEquals(Color(0xFFF2F3FA), AluerTokens.Light.surfaceContainerLow)
        assertEquals(Color(0xFF111318), AluerTokens.Dark.background)
        assertEquals(Color(0xFF0C0E13), AluerTokens.Dark.surfaceContainerLowest)
        assertEquals(Color(0xFF0061A4), AluerTokens.Dark.inversePrimary)
        assertEquals(Color(0xFF146C2E), AluerTokens.SemanticLight.success)
        assertEquals(Color(0xFFFFD27D), AluerTokens.SemanticDark.warning)
        assertTrue(AluerTokens.Light.primary != AluerTokens.Dark.primary)
        assertNull(AluerTypography.bodySmall.fontStyle)
    }
}
