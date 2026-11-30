package com.hinnka.mycamera.ui.camera

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R

/** 万物追焦框的标注色（琥珀色，与 App 强调色同一视觉族，在明暗画面上都足够清楚）。 */
private val SubjectTrackColor = Color(0xFFFFC24B)
private val SubjectTrackLabelShadow = Shadow(Color.Black, Offset(0f, 1f), 3f)

/**
 * 万物追焦的取景框标注：细边框 + 四角短角标 + 框上方的状态小字。
 *
 * [trackBox] 为归一化 left/top/right/bottom，坐标系与预览画面一致（与人眼对焦输出的
 * 归一化坐标同源），因此可以直接铺在预览区域上用比例换算绘制。
 */
@Composable
fun SubjectTrackOverlay(
    trackBox: FloatArray?,
    isSubjectTracking: Boolean,
    isTargetLocked: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!isSubjectTracking) return
    if (trackBox == null || trackBox.size < 4) return

    val textMeasurer = rememberTextMeasurer()
    val labelStyle = TextStyle(
        color = Color.White,
        fontSize = 12.sp,
        shadow = SubjectTrackLabelShadow,
    )
    val trackingLabel = textMeasurer.measure(
        stringResource(R.string.cyber_focus_tracking),
        labelStyle,
    )
    val lockedLabel = textMeasurer.measure(
        stringResource(R.string.cyber_focus_locked),
        labelStyle,
    )

    Canvas(modifier = modifier) {
        val left = (trackBox[0] * size.width).coerceIn(0f, size.width)
        val top = (trackBox[1] * size.height).coerceIn(0f, size.height)
        val right = (trackBox[2] * size.width).coerceIn(left, size.width)
        val bottom = (trackBox[3] * size.height).coerceIn(top, size.height)
        val boxWidth = right - left
        val boxHeight = bottom - top
        if (boxWidth <= 1f || boxHeight <= 1f) return@Canvas

        val strokeWidth = 1.75.dp.toPx()
        val cornerLength = (minOf(boxWidth, boxHeight) * 0.22f)
            .coerceIn(10.dp.toPx(), 18.dp.toPx())

        // 细边框：半透明，避免遮挡画面细节。
        drawRect(
            color = SubjectTrackColor.copy(alpha = 0.55f),
            topLeft = Offset(left, top),
            size = Size(boxWidth, boxHeight),
            style = Stroke(width = strokeWidth),
        )

        // 四角短角标
        drawLine(SubjectTrackColor, Offset(left, top), Offset(left + cornerLength, top), strokeWidth)
        drawLine(SubjectTrackColor, Offset(left, top), Offset(left, top + cornerLength), strokeWidth)
        drawLine(SubjectTrackColor, Offset(right, top), Offset(right - cornerLength, top), strokeWidth)
        drawLine(SubjectTrackColor, Offset(right, top), Offset(right, top + cornerLength), strokeWidth)
        drawLine(
            SubjectTrackColor,
            Offset(left, bottom),
            Offset(left + cornerLength, bottom),
            strokeWidth,
        )
        drawLine(
            SubjectTrackColor,
            Offset(left, bottom),
            Offset(left, bottom - cornerLength),
            strokeWidth,
        )
        drawLine(
            SubjectTrackColor,
            Offset(right, bottom),
            Offset(right - cornerLength, bottom),
            strokeWidth,
        )
        drawLine(
            SubjectTrackColor,
            Offset(right, bottom),
            Offset(right, bottom - cornerLength),
            strokeWidth,
        )

        // 框上方的状态小字：「已锁定」/「追焦中」
        val label = if (isTargetLocked) lockedLabel else trackingLabel
        val gap = 6.dp.toPx()
        val labelLeft = (left + boxWidth * 0.5f - label.size.width * 0.5f)
            .coerceIn(0f, (size.width - label.size.width).coerceAtLeast(0f))
        val labelTop = (top - label.size.height - gap)
            .coerceIn(0f, (size.height - label.size.height).coerceAtLeast(0f))
        drawText(label, topLeft = Offset(labelLeft, labelTop))
    }
}
