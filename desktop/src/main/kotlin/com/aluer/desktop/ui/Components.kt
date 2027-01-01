package com.aluer.desktop.ui

import com.aluer.desktop.data.JavaRuntime
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 状态点：用语义色小圆点辅助文字标签，避免仅靠颜色传达状态。 */
@Composable
fun StatusDot(
    severityKey: String,
    modifier: Modifier = Modifier,
    size: Dp = 8.dp,
) {
    val color = LocalAluerSemanticColors.current.colorFor(severityKey)
    Box(modifier.size(size).clip(CircleShape).background(color))
}

/**
 * 语义徽标：显示状态文字 + 语义色（圆点/文字/容器/边框）。
 *
 * WHY：仅用颜色区分严重度对色弱用户不友好，故同时展示文字标签与圆点；
 * 颜色由 AluerTokens.Semantic* 提供，深色与浅色主题下均有足够对比度。
 */
@Composable
fun SeverityBadge(
    text: String,
    severityKey: String,
    modifier: Modifier = Modifier,
) {
    val color = LocalAluerSemanticColors.current.colorFor(severityKey)
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = color.copy(alpha = 0.14f),
        contentColor = color,
        border = BorderStroke(1.dp, color.copy(alpha = 0.35f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(color))
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * KPI 指标卡。
 *
 * @param progress 0–1 的真实比例值；非 null 时绘制 Canvas 进度条
 */
@Composable
fun KpiCard(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
    unit: String = "",
    subtitle: String = "",
    severityKey: String = "info",
    progress: Float? = null,
) {
    val semantic = LocalAluerSemanticColors.current
    val accent = semantic.colorFor(severityKey)
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusDot(severityKey)
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (unit.isNotBlank()) {
                    Text(
                        text = unit,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 3.dp),
                    )
                }
            }
            if (progress != null) {
                CanvasProgressBar(
                    progress = progress,
                    color = accent,
                    height = 5.dp,
                )
            }
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 统一内容分区卡片：标题/副标题/右侧操作区 + 内容槽。 */
@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                    content = actions,
                )
            }
            Spacer(Modifier.height(AluerSpacing.md))
            content()
        }
    }
}

/** 页面标题行（页面内部的次级标题与操作按钮）。 */
@Composable
fun PageHeader(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AluerSpacing.lg),
    ) {
        Column(Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.headlineSmall)
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
            content = actions,
        )
    }
}

/** 数据表列定义。 */
data class TableColumn(
    val title: String,
    val weight: Float = 1f,
    val align: TextAlign = TextAlign.Start,
)

/**
 * 通用数据表（Material 3 表面容器 + 可选行选中/点击）。
 *
 * WHY：管理页面大量重复“表头 + 行 + 分隔线”的展示逻辑，抽成单一组件后各页只需传入
 * 文本矩阵；选中高亮与点击回调用于联动 Agent/Profile/网络 IP 详情面板。
 */
@Composable
fun DataTable(
    columns: List<TableColumn>,
    rows: List<List<String>>,
    modifier: Modifier = Modifier,
    rowHeight: Dp = 46.dp,
    selectedIndex: Int? = null,
    onRowClick: ((Int) -> Unit)? = null,
    emptyText: String = "暂无数据",
) {
    val safeColumns = if (columns.isEmpty()) listOf(TableColumn("内容")) else columns
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f))
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                safeColumns.forEach { column ->
                    Text(
                        text = column.title,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = column.align,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(column.weight),
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            if (rows.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = emptyText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                rows.forEachIndexed { rowIndex, row ->
                    val selected = selectedIndex == rowIndex
                    val background = if (selected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                    } else {
                        Color.Transparent
                    }
                    val clickModifier = if (onRowClick != null) {
                        Modifier.clickable { onRowClick(rowIndex) }
                    } else {
                        Modifier
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(background)
                            .then(clickModifier)
                            .heightIn(min = rowHeight)
                            .padding(horizontal = 20.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        safeColumns.forEachIndexed { colIndex, column ->
                            val cell = row.getOrNull(colIndex) ?: ""
                            Text(
                                text = cell.ifBlank { "-" },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                textAlign = column.align,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(column.weight),
                            )
                        }
                    }
                    if (rowIndex != rows.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    }
                }
            }
        }
    }
}

/** 加载态。 */
@Composable
fun LoadingState(
    modifier: Modifier = Modifier,
    text: String = "正在加载…",
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(AluerSpacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AluerSpacing.md),
    ) {
        CircularProgressIndicator(strokeWidth = 3.dp, modifier = Modifier.size(28.dp))
        Text(text = text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 空态。 */
@Composable
fun EmptyState(
    title: String = "暂无数据",
    modifier: Modifier = Modifier,
    description: String = "",
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = AluerSpacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "—",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(text = title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        if (description.isNotBlank()) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 错误态（带可选重试）。 */
@Composable
fun ErrorState(
    message: String,
    modifier: Modifier = Modifier,
    details: String? = null,
    onRetry: (() -> Unit)? = null,
) {
    var showDetails by remember(message, details) { mutableStateOf(false) }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.75f),
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Row(
            modifier = Modifier.padding(AluerSpacing.lg),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
        ) {
            Column(Modifier.weight(1f)) {
                Text(text = "加载失败", style = MaterialTheme.typography.titleSmall)
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 2.dp),
                )
                if (!details.isNullOrBlank()) {
                    TextButton(onClick = { showDetails = !showDetails }) {
                        Text(if (showDetails) "收起诊断信息" else "查看诊断信息")
                    }
                    if (showDetails) {
                        Text(
                            text = details,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        )
                    }
                }
            }
            if (onRetry != null) {
                OutlinedButton(onClick = onRetry) { Text("重试") }
            }
        }
    }
}

/** 已有缓存数据时的轻量错误横幅，不遮挡页面主体。 */
@Composable
fun InlineErrorBanner(
    message: String,
    modifier: Modifier = Modifier,
    details: String? = null,
    onRetry: (() -> Unit)? = null,
) {
    var showDetails by remember(message, details) { mutableStateOf(false) }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = AluerSpacing.md, vertical = AluerSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
        ) {
            StatusDot("critical", size = 7.dp)
            Column(Modifier.weight(1f)) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!details.isNullOrBlank()) {
                    TextButton(onClick = { showDetails = !showDetails }) {
                        Text(if (showDetails) "收起诊断信息" else "查看诊断信息")
                    }
                    if (showDetails) {
                        Text(
                            text = details,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        )
                    }
                }
            }
            if (onRetry != null) {
                TextButton(onClick = onRetry) { Text("重试") }
            }
        }
    }
}

/**
 * 通用确认对话框。
 *
 * WHY：护盾 SHELTER 切换、网络隔离、删除 Profile/Hook、Agent 命令等高风险操作都需要
 * 二次确认；可选填写原因并由调用方决定是否必填，避免误触造成生产影响。
 */
@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    confirmLabel: String = "确认",
    dismissLabel: String = "取消",
    danger: Boolean = false,
    showReason: Boolean = false,
    requireReason: Boolean = false,
    reasonLabel: String = "操作原因",
    reasonPlaceholder: String = "说明本次操作原因（写入审计日志）",
    initialReason: String = "",
    confirmEnabled: Boolean = true,
    extraContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
    var reason by remember(initialReason) { mutableStateOf(initialReason) }
    val confirmColors = if (danger) {
        ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
        )
    } else {
        ButtonDefaults.buttonColors()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(
                modifier = Modifier
                    .widthIn(min = 320.dp, max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AluerSpacing.md),
            ) {
                Text(text = message, style = MaterialTheme.typography.bodyMedium)
                if (extraContent != null) extraContent()
                if (showReason || requireReason) {
                    OutlinedTextField(
                        value = reason,
                        onValueChange = { reason = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(reasonLabel + if (requireReason) "（必填）" else "（可选）") },
                        placeholder = { Text(reasonPlaceholder) },
                        singleLine = true,
                        isError = requireReason && reason.isBlank(),
                        supportingText = if (requireReason && reason.isBlank()) {
                            { Text("请输入原因") }
                        } else {
                            null
                        },
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(reason.trim()) },
                enabled = confirmEnabled && (!requireReason || reason.isNotBlank()),
                colors = confirmColors,
            ) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(dismissLabel) }
        },
    )
}

/** 详情面板中的键值对行。 */
@Composable
fun KeyValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    mono: Boolean = false,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(min = 96.dp, max = 150.dp),
        )
        Text(
            text = value.ifBlank { "-" },
            style = MaterialTheme.typography.bodySmall,
            fontFamily = if (mono) FontFamily.Monospace else null,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Java 运行时选择器：部署时可先检测系统 Java，再从列表中选择。
 *
 * 空路径表示“自动选择”：后端会按服务端最低 Java 要求匹配，缺少兼容版本时按配置下载托管 Temurin。
 */
@Composable
fun JavaRuntimeSelector(
    runtimes: List<JavaRuntime>,
    selectedPath: String,
    onSelect: (String) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    requiredMajor: Int? = null,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
        ) {
            Column(Modifier.weight(1f)) {
                Text("Java 运行时", style = MaterialTheme.typography.titleSmall)
                Text(
                    text = when {
                        loading -> "正在检测系统 Java…"
                        runtimes.isEmpty() -> "未检测到系统 Java；部署时将自动下载托管 Temurin"
                        else -> "检测到 ${runtimes.size} 个 Java 运行时，选择本次部署使用的 Java"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = onRefresh, enabled = !loading) {
                Text(if (loading) "检测中…" else "重新检测")
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onSelect("") },
            shape = RoundedCornerShape(10.dp),
            color = if (selectedPath.isBlank()) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(
                1.dp,
                if (selectedPath.isBlank()) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outlineVariant,
            ),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("自动选择", style = MaterialTheme.typography.bodySmall)
                    Text(
                        "按服务端版本要求匹配，缺少兼容 Java 时自动下载托管 Temurin",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (selectedPath.isBlank()) Text("✓", color = MaterialTheme.colorScheme.primary)
            }
        }
        if (runtimes.isNotEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 176.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                runtimes.forEach { runtime ->
                    val incompatible = requiredMajor != null && runtime.majorVersion > 0 && runtime.majorVersion < requiredMajor
                    val selected = selectedPath == runtime.path
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = !incompatible) { onSelect(runtime.path) },
                        shape = RoundedCornerShape(10.dp),
                        color = when {
                            selected -> MaterialTheme.colorScheme.secondaryContainer
                            incompatible -> MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.5f)
                            else -> MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.secondary) else null,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    buildString {
                                        append("Java ${runtime.majorVersion.takeIf { it > 0 } ?: runtime.version}")
                                        if (runtime.version.isNotBlank() && runtime.majorVersion > 0) append(" · ${runtime.version}")
                                        if (runtime.managed) append(" · Aluer 托管")
                                        if (incompatible) append(" · 不满足 Java ≥ $requiredMajor")
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (incompatible) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    listOf(runtime.vendor.takeIf { it.isNotBlank() }, runtime.path).filterNotNull().joinToString(" · "),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (selected) Text("✓", color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
        if (selectedPath.isNotBlank() && runtimes.none { it.path == selectedPath }) {
            Text(
                "当前使用手动指定的 Java：$selectedPath",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 文本域辅助：多行等宽文本框（JSON、Prompt、模板）。 */
@Composable
fun MonoTextArea(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    minLines: Int = 5,
    readOnly: Boolean = false,
    placeholder: String = "",
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        label = { Text(label) },
        placeholder = if (placeholder.isNotBlank()) ({ Text(placeholder) }) else null,
        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        minLines = minLines,
        readOnly = readOnly,
    )
}
