package com.aluer.desktop.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aluer.desktop.ui.AluerDensity
import com.aluer.desktop.ui.AluerSpacing

/** Android Settings 常用的线性图标（手绘 Canvas，避免引入额外图标依赖）。 */
enum class SettingsGlyph {
    SEARCH,
    CHEVRON_RIGHT,
    CHEVRON_DOWN,
    BACK,
    MORE,
    REFRESH,
    SUN,
    MOON,
    PLUS,
    PLAY,
    STOP,
    RESTART,
    DELETE,
    UPLOAD,
    DOWNLOAD,
    SERVER,
    NETWORK,
    SHIELD,
    LOGS,
    TERMINAL,
    USERS,
    ROBOT,
    LINK,
    LAYERS,
    MODULES,
    AUDIT,
    HOME,
    LOCK,
    TUNE,
    FOLDER,
    INFO,
    CHECK,
    WARNING,
    PALETTE,
    KEY,
    CABLE,
}

/**
 * Android Settings 风格的分组卡片：分组标题位于卡片外上方，卡片为大圆角 tonal 表面。
 */
@Composable
fun SettingsGroup(
    title: String? = null,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
    ) {
        if (!title.isNullOrBlank()) {
            Column(modifier = Modifier.padding(horizontal = 20.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 0.dp,
        ) {
            Column(modifier = Modifier.fillMaxWidth(), content = content)
        }
    }
}

/**
 * Android Settings 列表项：左侧 40dp 圆形 tonal 图标 + 标题/摘要 + 右侧 trailing / chevron。
 */
@Composable
fun SettingsRow(
    title: String,
    modifier: Modifier = Modifier,
    summary: String? = null,
    icon: (@Composable () -> Unit)? = null,
    iconTint: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    iconContainerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    showDivider: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    val clickable = if (onClick != null) {
        Modifier.clickable(enabled = enabled) { onClick() }
    } else {
        Modifier
    }
    val contentAlpha = if (enabled) 1f else 0.38f
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(clickable)
                .heightIn(min = AluerDensity.settingsRowHeight)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (icon != null) {
                Box(
                    modifier = Modifier
                        .size(AluerDensity.settingsIconSize)
                        .clip(CircleShape)
                        .background(if (enabled) iconContainerColor else iconContainerColor.copy(alpha = 0.35f)),
                    contentAlignment = Alignment.Center,
                ) {
                    icon()
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!summary.isNullOrBlank()) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            if (trailing != null) {
                trailing()
            } else if (onClick != null) {
                SettingsGlyphIcon(
                    glyph = SettingsGlyph.CHEVRON_RIGHT,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = if (icon != null) 72.dp else 16.dp, end = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            )
        }
    }
}

/** Android Settings 开关行。 */
@Composable
fun SettingsSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    icon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    showDivider: Boolean = true,
) {
    SettingsRow(
        title = title,
        summary = summary,
        icon = icon,
        modifier = modifier,
        enabled = enabled,
        showDivider = showDivider,
        trailing = {
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
            )
        },
    )
}

/** Android Settings 圆角搜索栏。 */
@Composable
fun SettingsSearchBar(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "搜索设置",
) {
    Surface(
        modifier = modifier.fillMaxWidth().height(52.dp),
        shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsGlyphIcon(
                glyph = SettingsGlyph.SEARCH,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.weight(1f),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                decorationBox = { innerTextField ->
                    Box {
                        if (value.isEmpty()) {
                            Text(
                                text = placeholder,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        innerTextField()
                    }
                },
            )
            if (value.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .clickable { onValueChange("") },
                    contentAlignment = Alignment.Center,
                ) {
                    SettingsGlyphIcon(
                        glyph = SettingsGlyph.DELETE,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }
    }
}

/** Android Settings 子页分区标签（圆角 tonal pill 选中）。 */
@Composable
fun SettingsSegmentedTabs(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            tabs.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                Surface(
                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable { onSelect(index) },
                    shape = RoundedCornerShape(14.dp),
                    color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                    contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                ) {
                    Box(
                        modifier = Modifier.padding(vertical = 10.dp, horizontal = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** Android Settings 详情页顶部大标题栏（页面主标题 + 说明 + 操作区）。 */
@Composable
fun SettingsPageTopBar(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(start = 32.dp, end = 24.dp, top = 20.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
    ) {
        if (onBack != null) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable { onBack() },
                contentAlignment = Alignment.Center,
            ) {
                SettingsGlyphIcon(SettingsGlyph.BACK, MaterialTheme.colorScheme.onSurface, Modifier.size(22.dp))
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
            content = actions,
        )
    }
}

/** 圆形图标按钮（Android 设置顶栏/工具栏使用）。 */
@Composable
fun SettingsIconButton(
    glyph: SettingsGlyph,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Surface(
        modifier = modifier.size(40.dp).clip(CircleShape).clickable(enabled = enabled) { onClick() },
        shape = CircleShape,
        color = Color.Transparent,
        contentColor = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
    ) {
        Box(contentAlignment = Alignment.Center) {
            SettingsGlyphIcon(glyph, if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f), Modifier.size(20.dp))
        }
    }
}

/** Android Settings 风格小标题（卡片内分区或页面分组用）。 */
@Composable
fun SettingsSectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(horizontal = 4.dp),
    )
}

/** 手绘线性图标。 */
@Composable
fun SettingsGlyphIcon(
    glyph: SettingsGlyph,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp? = null,
) {
    Canvas(modifier = if (size != null) modifier.size(size) else modifier) {
        val w = this.size.width
        val h = this.size.height
        val sw = 1.7.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float = sw) =
            drawLine(tint, Offset(w * x1, h * y1), Offset(w * x2, h * y2), strokeWidth = width, cap = StrokeCap.Round)
        fun circle(cx: Float, cy: Float, r: Float, fill: Boolean = false) {
            if (fill) drawCircle(tint, radius = w * r, center = Offset(w * cx, h * cy))
            else drawCircle(tint, radius = w * r, center = Offset(w * cx, h * cy), style = stroke)
        }
        fun roundRect(l: Float, t: Float, r: Float, b: Float, radius: Float = 2.5f) {
            drawRoundRect(
                color = tint,
                topLeft = Offset(w * l, h * t),
                size = Size(w * (r - l), h * (b - t)),
                cornerRadius = CornerRadius(w * radius / 10f),
                style = stroke,
            )
        }
        when (glyph) {
            SettingsGlyph.SEARCH -> {
                circle(0.43f, 0.43f, 0.26f)
                line(0.62f, 0.62f, 0.84f, 0.84f)
            }
            SettingsGlyph.CHEVRON_RIGHT -> {
                line(0.36f, 0.2f, 0.66f, 0.5f)
                line(0.66f, 0.5f, 0.36f, 0.8f)
            }
            SettingsGlyph.CHEVRON_DOWN -> {
                line(0.22f, 0.36f, 0.5f, 0.66f)
                line(0.5f, 0.66f, 0.78f, 0.36f)
            }
            SettingsGlyph.BACK -> {
                line(0.8f, 0.5f, 0.22f, 0.5f)
                line(0.22f, 0.5f, 0.46f, 0.26f)
                line(0.22f, 0.5f, 0.46f, 0.74f)
            }
            SettingsGlyph.MORE -> {
                circle(0.22f, 0.5f, 0.06f, fill = true)
                circle(0.5f, 0.5f, 0.06f, fill = true)
                circle(0.78f, 0.5f, 0.06f, fill = true)
            }
            SettingsGlyph.REFRESH -> {
                drawArc(tint, 40f, 280f, false, Offset(w * 0.16f, h * 0.16f), Size(w * 0.68f, h * 0.68f), style = stroke)
                line(0.74f, 0.18f, 0.76f, 0.38f)
                line(0.76f, 0.38f, 0.56f, 0.36f)
            }
            SettingsGlyph.SUN -> {
                circle(0.5f, 0.5f, 0.2f)
                for (i in 0 until 8) {
                    val angle = Math.toRadians((i * 45).toDouble())
                    val c = kotlin.math.cos(angle).toFloat()
                    val s = kotlin.math.sin(angle).toFloat()
                    line(0.5f + c * 0.32f, 0.5f + s * 0.32f, 0.5f + c * 0.44f, 0.5f + s * 0.44f)
                }
            }
            SettingsGlyph.MOON -> {
                val path = Path().apply {
                    moveTo(w * 0.72f, h * 0.18f)
                    quadraticBezierTo(w * 0.2f, h * 0.25f, w * 0.36f, h * 0.78f)
                    quadraticBezierTo(w * 0.75f, h * 0.86f, w * 0.8f, h * 0.5f)
                    quadraticBezierTo(w * 0.55f, h * 0.6f, w * 0.62f, h * 0.28f)
                }
                drawPath(path, tint, style = stroke)
            }
            SettingsGlyph.PLUS -> {
                line(0.5f, 0.18f, 0.5f, 0.82f)
                line(0.18f, 0.5f, 0.82f, 0.5f)
            }
            SettingsGlyph.PLAY -> {
                val path = Path().apply {
                    moveTo(w * 0.28f, h * 0.18f)
                    lineTo(w * 0.82f, h * 0.5f)
                    lineTo(w * 0.28f, h * 0.82f)
                    close()
                }
                drawPath(path, tint, style = stroke)
            }
            SettingsGlyph.STOP -> roundRect(0.25f, 0.25f, 0.75f, 0.75f)
            SettingsGlyph.RESTART -> {
                drawArc(tint, 30f, 290f, false, Offset(w * 0.16f, h * 0.16f), Size(w * 0.68f, h * 0.68f), style = stroke)
                line(0.78f, 0.16f, 0.78f, 0.38f)
                line(0.78f, 0.38f, 0.56f, 0.36f)
            }
            SettingsGlyph.DELETE -> {
                line(0.2f, 0.28f, 0.8f, 0.28f)
                roundRect(0.28f, 0.28f, 0.72f, 0.84f)
                line(0.38f, 0.18f, 0.62f, 0.18f)
                line(0.42f, 0.42f, 0.42f, 0.7f)
                line(0.58f, 0.42f, 0.58f, 0.7f)
            }
            SettingsGlyph.UPLOAD -> {
                line(0.5f, 0.75f, 0.5f, 0.2f)
                line(0.5f, 0.2f, 0.3f, 0.4f)
                line(0.5f, 0.2f, 0.7f, 0.4f)
                line(0.18f, 0.8f, 0.82f, 0.8f)
            }
            SettingsGlyph.DOWNLOAD -> {
                line(0.5f, 0.2f, 0.5f, 0.74f)
                line(0.5f, 0.74f, 0.3f, 0.54f)
                line(0.5f, 0.74f, 0.7f, 0.54f)
                line(0.18f, 0.8f, 0.82f, 0.8f)
            }
            SettingsGlyph.SERVER -> {
                roundRect(0.12f, 0.14f, 0.88f, 0.44f)
                roundRect(0.12f, 0.56f, 0.88f, 0.86f)
                circle(0.26f, 0.29f, 0.04f, fill = true)
                circle(0.26f, 0.71f, 0.04f, fill = true)
            }
            SettingsGlyph.NETWORK -> {
                circle(0.5f, 0.5f, 0.34f)
                drawOval(tint, Offset(w * 0.3f, h * 0.16f), Size(w * 0.4f, h * 0.68f), style = stroke)
                line(0.16f, 0.5f, 0.84f, 0.5f)
            }
            SettingsGlyph.SHIELD -> {
                val path = Path().apply {
                    moveTo(w * 0.5f, h * 0.1f)
                    lineTo(w * 0.84f, h * 0.24f)
                    lineTo(w * 0.78f, h * 0.66f)
                    lineTo(w * 0.5f, h * 0.9f)
                    lineTo(w * 0.22f, h * 0.66f)
                    lineTo(w * 0.16f, h * 0.24f)
                    close()
                }
                drawPath(path, tint, style = stroke)
            }
            SettingsGlyph.LOGS, SettingsGlyph.TERMINAL -> {
                roundRect(0.08f, 0.14f, 0.92f, 0.86f, radius = 3f)
                line(0.24f, 0.36f, 0.36f, 0.5f)
                line(0.36f, 0.5f, 0.24f, 0.64f)
                line(0.46f, 0.64f, 0.7f, 0.64f)
            }
            SettingsGlyph.USERS -> {
                circle(0.5f, 0.32f, 0.16f)
                drawArc(tint, 180f, 180f, false, Offset(w * 0.2f, h * 0.5f), Size(w * 0.6f, h * 0.5f), style = stroke)
            }
            SettingsGlyph.ROBOT -> {
                roundRect(0.16f, 0.24f, 0.84f, 0.82f, radius = 2.5f)
                circle(0.36f, 0.48f, 0.05f, fill = true)
                circle(0.64f, 0.48f, 0.05f, fill = true)
                line(0.4f, 0.66f, 0.6f, 0.66f)
            }
            SettingsGlyph.LINK -> {
                roundRect(0.08f, 0.32f, 0.56f, 0.62f, radius = 4f)
                roundRect(0.44f, 0.42f, 0.92f, 0.72f, radius = 4f)
            }
            SettingsGlyph.LAYERS, SettingsGlyph.MODULES -> {
                for (i in 0..2) {
                    val y = 0.24f + i * 0.18f
                    line(0.14f, y, 0.86f, y)
                }
            }
            SettingsGlyph.AUDIT -> {
                roundRect(0.22f, 0.12f, 0.78f, 0.88f, radius = 1.5f)
                line(0.35f, 0.34f, 0.65f, 0.34f)
                line(0.35f, 0.5f, 0.65f, 0.5f)
                line(0.35f, 0.66f, 0.54f, 0.66f)
            }
            SettingsGlyph.HOME -> {
                line(0.12f, 0.5f, 0.5f, 0.16f)
                line(0.5f, 0.16f, 0.88f, 0.5f)
                roundRect(0.22f, 0.46f, 0.78f, 0.86f)
            }
            SettingsGlyph.LOCK, SettingsGlyph.KEY -> {
                roundRect(0.22f, 0.46f, 0.78f, 0.86f, radius = 2f)
                drawArc(tint, 180f, 180f, false, Offset(w * 0.3f, h * 0.16f), Size(w * 0.4f, h * 0.5f), style = stroke)
                circle(0.5f, 0.64f, 0.06f, fill = true)
            }
            SettingsGlyph.TUNE -> {
                line(0.18f, 0.28f, 0.82f, 0.28f)
                line(0.18f, 0.5f, 0.82f, 0.5f)
                line(0.18f, 0.72f, 0.82f, 0.72f)
                circle(0.36f, 0.28f, 0.07f, fill = true)
                circle(0.64f, 0.5f, 0.07f, fill = true)
                circle(0.44f, 0.72f, 0.07f, fill = true)
            }
            SettingsGlyph.FOLDER -> {
                val path = Path().apply {
                    moveTo(w * 0.12f, h * 0.26f)
                    lineTo(w * 0.42f, h * 0.26f)
                    lineTo(w * 0.52f, h * 0.38f)
                    lineTo(w * 0.88f, h * 0.38f)
                    lineTo(w * 0.88f, h * 0.8f)
                    lineTo(w * 0.12f, h * 0.8f)
                    close()
                }
                drawPath(path, tint, style = stroke)
            }
            SettingsGlyph.INFO -> {
                circle(0.5f, 0.5f, 0.38f)
                circle(0.5f, 0.32f, 0.04f, fill = true)
                line(0.5f, 0.44f, 0.5f, 0.68f)
            }
            SettingsGlyph.CHECK -> {
                line(0.2f, 0.52f, 0.42f, 0.74f)
                line(0.42f, 0.74f, 0.82f, 0.28f)
            }
            SettingsGlyph.WARNING -> {
                line(0.5f, 0.14f, 0.9f, 0.84f)
                line(0.9f, 0.84f, 0.1f, 0.84f)
                line(0.1f, 0.84f, 0.5f, 0.14f)
                line(0.5f, 0.36f, 0.5f, 0.62f)
                circle(0.5f, 0.73f, 0.04f, fill = true)
            }
            SettingsGlyph.PALETTE -> {
                drawArc(tint, 0f, 360f, true, Offset(w * 0.12f, h * 0.12f), Size(w * 0.76f, h * 0.76f), style = stroke)
                circle(0.4f, 0.34f, 0.06f, fill = true)
                circle(0.63f, 0.42f, 0.06f, fill = true)
                circle(0.4f, 0.62f, 0.06f, fill = true)
            }
            SettingsGlyph.CABLE -> {
                line(0.2f, 0.26f, 0.2f, 0.5f)
                line(0.8f, 0.26f, 0.8f, 0.5f)
                drawArc(tint, 0f, 180f, false, Offset(w * 0.2f, h * 0.34f), Size(w * 0.6f, h * 0.5f), style = stroke)
                line(0.5f, 0.7f, 0.5f, 0.86f)
            }
        }
    }
}
