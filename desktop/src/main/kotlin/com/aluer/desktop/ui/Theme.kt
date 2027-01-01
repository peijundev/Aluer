package com.aluer.desktop.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Material 3 设计令牌（桌面端 Material 3 语义色）。
 *
 * WHY：桌面端打包后无法可靠读取仓库内的 JSON 文件，因此把共享令牌固化为 Kotlin 常量，
 * 并保留与 JSON 相同的角色命名；修改令牌时两端仍按同一份定义手动/脚本同步。
 * 颜色使用 ARGB 0xFF 前缀完全不透明值，深浅两套各自完整，Theme 切换时不依赖动态配色。
 */
object AluerTokens {
    object Light {
        val primary = Color(0xFF1B5E8C)
        val onPrimary = Color(0xFFFFFFFF)
        val primaryContainer = Color(0xFFD3E5F8)
        val onPrimaryContainer = Color(0xFF0A2D4A)
        val secondary = Color(0xFF4E6173)
        val onSecondary = Color(0xFFFFFFFF)
        val secondaryContainer = Color(0xFFD7E4F0)
        val onSecondaryContainer = Color(0xFF132330)
        val tertiary = Color(0xFF2C6E75)
        val onTertiary = Color(0xFFFFFFFF)
        val tertiaryContainer = Color(0xFFB8E4E8)
        val onTertiaryContainer = Color(0xFF00363C)
        val error = Color(0xFFB3261E)
        val onError = Color(0xFFFFFFFF)
        val errorContainer = Color(0xFFF9DEDC)
        val onErrorContainer = Color(0xFF410E0B)
        val background = Color(0xFFF7F9FC)
        val onBackground = Color(0xFF171C22)
        val surface = Color(0xFFF7F9FC)
        val onSurface = Color(0xFF171C22)
        val surfaceVariant = Color(0xFFDDE3EA)
        val onSurfaceVariant = Color(0xFF40484F)
        val outline = Color(0xFF70787F)
        val outlineVariant = Color(0xFFC0C8CF)
        val scrim = Color(0xFF000000)
        val inverseSurface = Color(0xFF2C3136)
        val inverseOnSurface = Color(0xFFEEF1F5)
        val inversePrimary = Color(0xFF9CCBFF)
        val surfaceContainerLowest = Color(0xFFFFFFFF)
        val surfaceContainerLow = Color(0xFFF1F4F8)
        val surfaceContainer = Color(0xFFEBEFF4)
        val surfaceContainerHigh = Color(0xFFE5E9EF)
        val surfaceContainerHighest = Color(0xFFDFE4EA)
    }

    object Dark {
        val primary = Color(0xFF9CCBFF)
        val onPrimary = Color(0xFF003258)
        val primaryContainer = Color(0xFF174A73)
        val onPrimaryContainer = Color(0xFFD3E5FF)
        val secondary = Color(0xFFB4C5D6)
        val onSecondary = Color(0xFF1F2E3B)
        val secondaryContainer = Color(0xFF354654)
        val onSecondaryContainer = Color(0xFFD0E1F2)
        val tertiary = Color(0xFF8FD0D8)
        val onTertiary = Color(0xFF00373D)
        val tertiaryContainer = Color(0xFF144B52)
        val onTertiaryContainer = Color(0xFFACE6EC)
        val error = Color(0xFFFFB4AB)
        val onError = Color(0xFF690005)
        val errorContainer = Color(0xFF93000A)
        val onErrorContainer = Color(0xFFFFDAD6)
        val background = Color(0xFF0B1117)
        val onBackground = Color(0xFFE0E5EB)
        val surface = Color(0xFF0B1117)
        val onSurface = Color(0xFFE0E5EB)
        val surfaceVariant = Color(0xFF3F474F)
        val onSurfaceVariant = Color(0xFFBFC8D0)
        val outline = Color(0xFF89929A)
        val outlineVariant = Color(0xFF3F474F)
        val scrim = Color(0xFF000000)
        val inverseSurface = Color(0xFFE0E5EB)
        val inverseOnSurface = Color(0xFF2C3136)
        val inversePrimary = Color(0xFF1B5E8C)
        val surfaceContainerLowest = Color(0xFF080D12)
        val surfaceContainerLow = Color(0xFF111922)
        val surfaceContainer = Color(0xFF151F29)
        val surfaceContainerHigh = Color(0xFF1B2732)
        val surfaceContainerHighest = Color(0xFF22303D)
    }

    /** 语义色：用于 SeverityBadge、状态点与图表，不随 Material 角色重映射而丢失含义。 */
    object SemanticLight {
        val info = Color(0xFF1B5E8C)
        val success = Color(0xFF1E6B3A)
        val warning = Color(0xFF8A5100)
        val critical = Color(0xFFB3261E)
        val unknown = Color(0xFF5B636A)
    }

    object SemanticDark {
        val info = Color(0xFF9CCBFF)
        val success = Color(0xFF7BD88F)
        val warning = Color(0xFFFFD27D)
        val critical = Color(0xFFFFB4AB)
        val unknown = Color(0xFFBFC8D0)
    }
}

/** 语义色集合，通过 CompositionLocal 提供给通用组件。 */
data class AluerSemanticColors(
    val info: Color,
    val success: Color,
    val warning: Color,
    val critical: Color,
    val unknown: Color,
) {
    /** 按 severityKey 取色；未知键回退 unknown，绝不让页面颜色缺失崩溃。 */
    fun colorFor(severityKey: String): Color = when (severityKey.trim().lowercase()) {
        "info" -> info
        "success", "ok", "up", "healthy" -> success
        "warning", "warn", "degraded" -> warning
        "critical", "error", "danger", "down" -> critical
        else -> unknown
    }
}

val LocalAluerSemanticColors = staticCompositionLocalOf {
    AluerSemanticColors(
        info = AluerTokens.SemanticDark.info,
        success = AluerTokens.SemanticDark.success,
        warning = AluerTokens.SemanticDark.warning,
        critical = AluerTokens.SemanticDark.critical,
        unknown = AluerTokens.SemanticDark.unknown,
    )
}

/** 间距令牌（spacing xs..xxxl）。 */
object AluerSpacing {
    val xs: Dp = 4.dp
    val sm: Dp = 8.dp
    val md: Dp = 12.dp
    val lg: Dp = 16.dp
    val xl: Dp = 24.dp
    val xxl: Dp = 32.dp
    val xxxl: Dp = 48.dp
}

/** 密度令牌（行高、导航栏宽度、顶栏高度）。 */
object AluerDensity {
    val comfortableRowHeight: Dp = 56.dp
    val compactRowHeight: Dp = 40.dp
    val navigationRailWidth: Dp = 88.dp
    val topBarHeight: Dp = 64.dp

    /** Android 设置平板双栏：左侧设置主列表宽度 / 右侧内容最大宽度 / 设置列表行最小高度。 */
    val settingsPaneWidth: Dp = 320.dp
    val settingsPaneMinWidth: Dp = 280.dp
    val settingsContentMaxWidth: Dp = 1120.dp
    val settingsRowHeight: Dp = 64.dp
    val settingsIconSize: Dp = 40.dp
}

/**
 * 形状令牌。
 *
 * 圆角保持克制：分组容器与卡片使用 10–12dp，页面与组件优先复用 MaterialTheme.shapes。
 */
val AluerShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(16.dp),
)

/** 字阶辅助：统一使用系统无衬线字体，按令牌填写字号/行高/字重。 */
private fun tokenStyle(size: Int, lineHeight: Int, weight: FontWeight): TextStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = lineHeight.sp,
)

/** 桌面端 Material 3 完整 Typography。 */
val AluerTypography = Typography(
    displayLarge = tokenStyle(57, 64, FontWeight.Normal),
    displayMedium = tokenStyle(45, 52, FontWeight.Normal),
    displaySmall = tokenStyle(36, 44, FontWeight.Normal),
    headlineLarge = tokenStyle(32, 40, FontWeight.Normal),
    headlineMedium = tokenStyle(28, 36, FontWeight.Normal),
    headlineSmall = tokenStyle(24, 32, FontWeight.Normal),
    titleLarge = tokenStyle(22, 28, FontWeight.Medium),
    titleMedium = tokenStyle(16, 24, FontWeight.Medium),
    titleSmall = tokenStyle(14, 20, FontWeight.Medium),
    bodyLarge = tokenStyle(16, 24, FontWeight.Normal),
    bodyMedium = tokenStyle(14, 20, FontWeight.Normal),
    bodySmall = tokenStyle(12, 16, FontWeight.Normal),
    labelLarge = tokenStyle(14, 20, FontWeight.Medium),
    labelMedium = tokenStyle(12, 16, FontWeight.Medium),
    labelSmall = tokenStyle(11, 16, FontWeight.Medium),
)

/** 根据深浅主题构造 Material 3 ColorScheme（纯函数，便于测试断言令牌映射）。 */
fun aluerColorScheme(darkTheme: Boolean): ColorScheme = if (darkTheme) {
    darkColorScheme(
        primary = AluerTokens.Dark.primary,
        onPrimary = AluerTokens.Dark.onPrimary,
        primaryContainer = AluerTokens.Dark.primaryContainer,
        onPrimaryContainer = AluerTokens.Dark.onPrimaryContainer,
        inversePrimary = AluerTokens.Dark.inversePrimary,
        secondary = AluerTokens.Dark.secondary,
        onSecondary = AluerTokens.Dark.onSecondary,
        secondaryContainer = AluerTokens.Dark.secondaryContainer,
        onSecondaryContainer = AluerTokens.Dark.onSecondaryContainer,
        tertiary = AluerTokens.Dark.tertiary,
        onTertiary = AluerTokens.Dark.onTertiary,
        tertiaryContainer = AluerTokens.Dark.tertiaryContainer,
        onTertiaryContainer = AluerTokens.Dark.onTertiaryContainer,
        background = AluerTokens.Dark.background,
        onBackground = AluerTokens.Dark.onBackground,
        surface = AluerTokens.Dark.surface,
        onSurface = AluerTokens.Dark.onSurface,
        surfaceVariant = AluerTokens.Dark.surfaceVariant,
        onSurfaceVariant = AluerTokens.Dark.onSurfaceVariant,
        surfaceTint = AluerTokens.Dark.primary,
        inverseSurface = AluerTokens.Dark.inverseSurface,
        inverseOnSurface = AluerTokens.Dark.inverseOnSurface,
        error = AluerTokens.Dark.error,
        onError = AluerTokens.Dark.onError,
        errorContainer = AluerTokens.Dark.errorContainer,
        onErrorContainer = AluerTokens.Dark.onErrorContainer,
        outline = AluerTokens.Dark.outline,
        outlineVariant = AluerTokens.Dark.outlineVariant,
        scrim = AluerTokens.Dark.scrim,
        surfaceBright = AluerTokens.Dark.surfaceContainerHigh,
        surfaceDim = AluerTokens.Dark.surfaceContainerLowest,
        surfaceContainerLowest = AluerTokens.Dark.surfaceContainerLowest,
        surfaceContainerLow = AluerTokens.Dark.surfaceContainerLow,
        surfaceContainer = AluerTokens.Dark.surfaceContainer,
        surfaceContainerHigh = AluerTokens.Dark.surfaceContainerHigh,
        surfaceContainerHighest = AluerTokens.Dark.surfaceContainerHighest,
    )
} else {
    lightColorScheme(
        primary = AluerTokens.Light.primary,
        onPrimary = AluerTokens.Light.onPrimary,
        primaryContainer = AluerTokens.Light.primaryContainer,
        onPrimaryContainer = AluerTokens.Light.onPrimaryContainer,
        inversePrimary = AluerTokens.Light.inversePrimary,
        secondary = AluerTokens.Light.secondary,
        onSecondary = AluerTokens.Light.onSecondary,
        secondaryContainer = AluerTokens.Light.secondaryContainer,
        onSecondaryContainer = AluerTokens.Light.onSecondaryContainer,
        tertiary = AluerTokens.Light.tertiary,
        onTertiary = AluerTokens.Light.onTertiary,
        tertiaryContainer = AluerTokens.Light.tertiaryContainer,
        onTertiaryContainer = AluerTokens.Light.onTertiaryContainer,
        background = AluerTokens.Light.background,
        onBackground = AluerTokens.Light.onBackground,
        surface = AluerTokens.Light.surface,
        onSurface = AluerTokens.Light.onSurface,
        surfaceVariant = AluerTokens.Light.surfaceVariant,
        onSurfaceVariant = AluerTokens.Light.onSurfaceVariant,
        surfaceTint = AluerTokens.Light.primary,
        inverseSurface = AluerTokens.Light.inverseSurface,
        inverseOnSurface = AluerTokens.Light.inverseOnSurface,
        error = AluerTokens.Light.error,
        onError = AluerTokens.Light.onError,
        errorContainer = AluerTokens.Light.errorContainer,
        onErrorContainer = AluerTokens.Light.onErrorContainer,
        outline = AluerTokens.Light.outline,
        outlineVariant = AluerTokens.Light.outlineVariant,
        scrim = AluerTokens.Light.scrim,
        surfaceBright = AluerTokens.Light.surfaceContainerLowest,
        surfaceDim = AluerTokens.Light.surfaceContainerHigh,
        surfaceContainerLowest = AluerTokens.Light.surfaceContainerLowest,
        surfaceContainerLow = AluerTokens.Light.surfaceContainerLow,
        surfaceContainer = AluerTokens.Light.surfaceContainer,
        surfaceContainerHigh = AluerTokens.Light.surfaceContainerHigh,
        surfaceContainerHighest = AluerTokens.Light.surfaceContainerHighest,
    )
}

/** 根据深浅主题返回对应语义色。 */
fun aluerSemanticColors(darkTheme: Boolean): AluerSemanticColors = if (darkTheme) {
    AluerSemanticColors(
        info = AluerTokens.SemanticDark.info,
        success = AluerTokens.SemanticDark.success,
        warning = AluerTokens.SemanticDark.warning,
        critical = AluerTokens.SemanticDark.critical,
        unknown = AluerTokens.SemanticDark.unknown,
    )
} else {
    AluerSemanticColors(
        info = AluerTokens.SemanticLight.info,
        success = AluerTokens.SemanticLight.success,
        warning = AluerTokens.SemanticLight.warning,
        critical = AluerTokens.SemanticLight.critical,
        unknown = AluerTokens.SemanticLight.unknown,
    )
}

/**
 * 应用级 Material 3 主题。
 *
 * 默认浅色（由上层 settings.darkTheme 决定）；同时注入语义色、字号与形状，
 * 页面只使用 MaterialTheme.colorScheme 与 LocalAluerSemanticColors.current 取色。
 */
@Composable
fun AluerTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalAluerSemanticColors provides aluerSemanticColors(darkTheme)) {
        MaterialTheme(
            colorScheme = aluerColorScheme(darkTheme),
            typography = AluerTypography,
            shapes = AluerShapes,
            content = content,
        )
    }
}
