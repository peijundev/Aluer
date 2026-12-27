package com.aluer.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max

/**
 * Canvas 折线图。
 *
 * WHY：内存历史是实时采样序列，图表需要在不引入额外图表库的前提下稳定重绘；
 * 直接用 Compose Canvas 绘制网格、面积填充、折线与最新点，数据来自真实的 overview 指标。
 * 当所有值相同（例如无 Minecraft 进程时为 0%）时自动扩展上下界，避免折线贴底无法辨认。
 */
@Composable
fun CanvasLineChart(
    values: List<Double>,
    modifier: Modifier = Modifier,
    lineColor: Color = MaterialTheme.colorScheme.primary,
    minValue: Double = 0.0,
    maxValue: Double = 100.0,
    showFill: Boolean = true,
) {
    val surfaceLow = MaterialTheme.colorScheme.surfaceContainerLow
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val emptyTextColor = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = modifier
            .clip(MaterialTheme.shapes.small)
            .background(surfaceLow),
        contentAlignment = Alignment.Center,
    ) {
        if (values.isEmpty()) {
            Text(
                text = "等待采样数据…",
                style = MaterialTheme.typography.bodySmall,
                color = emptyTextColor,
            )
            return@Box
        }
        Canvas(modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 6.dp)) {
            val width = size.width
            val height = size.height
            if (width <= 0f || height <= 0f) return@Canvas

            // 4 条水平参考线 + 4 条垂直参考线，帮助读取趋势而不喧宾夺主。
            for (i in 0..4) {
                val y = height * i / 4f
                drawLine(
                    color = gridColor.copy(alpha = 0.35f),
                    start = Offset(0f, y),
                    end = Offset(width, y),
                    strokeWidth = 1f,
                )
                val x = width * i / 4f
                drawLine(
                    color = gridColor.copy(alpha = 0.18f),
                    start = Offset(x, 0f),
                    end = Offset(x, height),
                    strokeWidth = 1f,
                )
            }

            val dataMin = values.minOrNull() ?: minValue
            val dataMax = values.maxOrNull() ?: maxValue
            var low = minOf(minValue, dataMin)
            var high = maxOf(maxValue, dataMax)
            if (high - low < 1e-6) {
                low -= 1.0
                high += 1.0
            }
            val span = high - low
            val count = values.size
            fun pointAt(index: Int, value: Double): Offset {
                val x = if (count <= 1) width / 2f else width * index / (count - 1).toFloat()
                val ratio = ((value.coerceIn(low, high) - low) / span).toFloat()
                val y = height - ratio * height
                return Offset(x, y)
            }

            val points = values.mapIndexed { index, value -> pointAt(index, value) }
            val linePath = Path()
            points.forEachIndexed { index, point ->
                if (index == 0) linePath.moveTo(point.x, point.y) else linePath.lineTo(point.x, point.y)
            }

            if (showFill && points.size >= 2) {
                val fillPath = Path().apply {
                    moveTo(points.first().x, height)
                    points.forEach { lineTo(it.x, it.y) }
                    lineTo(points.last().x, height)
                    close()
                }
                drawPath(fillPath, color = lineColor.copy(alpha = 0.16f))
            }
            if (points.size >= 2) {
                drawPath(
                    path = linePath,
                    color = lineColor,
                    style = Stroke(
                        width = 2.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            }
            // 最新采样点用实心圆标出，单点数据也能明确显示位置。
            val last = points.last()
            drawCircle(color = lineColor.copy(alpha = 0.25f), radius = 6.dp.toPx(), center = last)
            drawCircle(color = lineColor, radius = 3.dp.toPx(), center = last)
        }
        if (values.size == 1) {
            // 单点折线没有面积，保留占位说明避免用户误以为图表为空。
            Text(
                text = "已采样 1 个点，等待后续数据",
                style = MaterialTheme.typography.labelSmall,
                color = emptyTextColor,
                modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
            )
        }
    }
}

/**
 * Canvas 进度条。
 *
 * WHY：KPI 与风险分需要轻量、可精确控制圆角的进度条；相比 Material LinearProgressIndicator，
 * Canvas 版本能直接按语义色绘制单条进度并支持任意高度（包括细条与粗条）。
 */
@Composable
fun CanvasProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    height: Dp = 8.dp,
) {
    val clamped = progress.coerceIn(0f, 1f)
    Canvas(modifier = modifier.fillMaxWidth().height(height)) {
        val radius = size.height / 2f
        drawRoundRect(
            color = trackColor,
            cornerRadius = CornerRadius(radius, radius),
            size = Size(size.width, size.height),
        )
        val filledWidth = size.width * clamped
        if (filledWidth > 0f) {
            drawRoundRect(
                color = color,
                cornerRadius = CornerRadius(radius, radius),
                size = Size(max(filledWidth, size.height), size.height),
            )
        }
    }
}

/**
 * 小型 Canvas 状态条（用于表格行内的信号强度）。
 *
 * 与 [CanvasProgressBar] 相同但宽度可限定，避免在表格单元格中撑开列宽。
 */
@Composable
fun CanvasMiniBar(
    progress: Float,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    height: Dp = 6.dp,
) {
    val clamped = progress.coerceIn(0f, 1f)
    Canvas(modifier = modifier.fillMaxWidth().height(height)) {
        val radius = size.height / 2f
        drawRoundRect(
            color = color.copy(alpha = 0.18f),
            cornerRadius = CornerRadius(radius, radius),
            size = Size(size.width, size.height),
        )
        if (clamped > 0f) {
            drawRoundRect(
                color = color,
                cornerRadius = CornerRadius(radius, radius),
                size = Size(max(size.width * clamped, size.height), size.height),
            )
        }
    }
}
