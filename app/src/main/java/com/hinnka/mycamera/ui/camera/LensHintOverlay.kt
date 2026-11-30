package com.hinnka.mycamera.ui.camera

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.camera.CameraInfo
import com.hinnka.mycamera.camera.LensType
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** 提示停留时长：足够看清，又不会长期压住取景画面。 */
private const val LensHintVisibleMillis = 1_500L

/** 后置长焦达到该倍率时按潜望长焦显示。 */
private const val PeriscopeLensMinZoomRatio = 4.5f

private const val LensHintHorizontalPaddingDp = 14
private const val LensHintMinHeightDp = 30
private const val LensHintBackgroundAlpha = 0.55f
private const val LensHintFontSizeSp = 13
private const val LensHintLetterSpacingSp = -0.2f

/** 一次镜头提示的快照：镜头类型 + 该镜头的固有显示倍率。 */
private data class LensHint(
    val lensType: LensType,
    val zoomRatio: Float
)

/**
 * 取景画面上的镜头切换提示（如「5× 潜望长焦」）。
 *
 * 只跟随真实生效的镜头切换：[cameraInfo] 的 cameraId 变化才弹提示，同一镜头内变焦不会触发；
 * 连续快速切换时由 [LaunchedEffect] 重启计时，始终只有一个提示。
 */
@Composable
internal fun LensHintOverlay(
    cameraInfo: CameraInfo?,
    modifier: Modifier = Modifier
) {
    val cameraId = cameraInfo?.cameraId
    var hint by remember { mutableStateOf<LensHint?>(null) }
    var previousCameraId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(cameraId) {
        val current = cameraInfo ?: return@LaunchedEffect
        val previous = previousCameraId
        previousCameraId = cameraId
        // 首次进入取景（含切到前台）不打扰用户，只提示真正的镜头变化。
        if (previous == null || previous == cameraId) return@LaunchedEffect
        hint = LensHint(current.lensType, current.displayIntrinsicZoomRatio)
        delay(LensHintVisibleMillis)
        hint = null
    }

    AnimatedContent(
        targetState = hint,
        modifier = modifier,
        contentAlignment = Alignment.Center,
        transitionSpec = {
            val enter = if (initialState == null) fadeIn(tween(120)) else EnterTransition.None
            val exit = if (targetState == null) fadeOut(tween(220)) else ExitTransition.None
            (enter togetherWith exit).using(null)
        },
        label = "lensHint"
    ) { current ->
        val text = current?.let { lensHintText(it) }
        if (text != null) {
            Box(
                modifier = Modifier
                    .autoRotate()
                    .heightIn(min = LensHintMinHeightDp.dp)
                    .background(Color.Black.copy(alpha = LensHintBackgroundAlpha), CircleShape)
                    .padding(horizontal = LensHintHorizontalPaddingDp.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = text,
                    color = Color.White,
                    fontSize = LensHintFontSizeSp.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = LensHintLetterSpacingSp.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun lensHintText(hint: LensHint): String? {
    val typeRes = lensHintTypeRes(hint.lensType, hint.zoomRatio) ?: return null
    val typeLabel = stringResource(typeRes)
    if (hint.lensType == LensType.FRONT) {
        // 前摄没有焦段概念，只提示镜头本身。
        return typeLabel
    }
    return stringResource(R.string.lens_hint_format, formatLensHintZoom(hint.zoomRatio), typeLabel)
}

private fun lensHintTypeRes(lensType: LensType, zoomRatio: Float): Int? = when (lensType) {
    LensType.FRONT -> R.string.lens_hint_front
    LensType.BACK_MAIN -> R.string.lens_hint_main
    LensType.BACK_ULTRA_WIDE -> R.string.lens_hint_ultra_wide
    LensType.BACK_TELEPHOTO ->
        if (zoomRatio >= PeriscopeLensMinZoomRatio) R.string.lens_hint_periscope
        else R.string.lens_hint_telephoto
    // 微距镜头按最近对焦距离工作，没有可展示的焦段倍率，不弹提示。
    LensType.BACK_MACRO -> null
}

/** 最多一位小数，整数倍率显示为「1」「5」；与变焦条 formatZoomRatioLabel 的精度保持一致。 */
private fun formatLensHintZoom(ratio: Float): String {
    val safeRatio = if (ratio.isFinite() && ratio > 0f) ratio else 1f
    val rounded = (safeRatio * 10f).roundToInt() / 10f
    val whole = rounded.roundToInt()
    return if (abs(rounded - whole) < 0.001f) {
        whole.toString()
    } else {
        String.format(Locale.US, "%.1f", rounded)
    }
}
