package com.hinnka.mycamera.preview

import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 「万物追焦（CyberFocus）」的纯 Kotlin 跟踪内核，不依赖 OpenCV。
 *
 * 输入是逐行存储的降采样灰度帧（默认 160x120）。锁定后以锁定点为中心截取模板，
 * 使用零均值归一化互相关（ZNCC/NCC）在局部搜索窗内做模板匹配；匹配峰值连续低于
 * 阈值时判定目标丢失，随后切换到全帧降采样粗搜，实现主体出镜找回。
 *
 * 所有缓冲区在构造时一次性分配，跟踪过程中不再创建大数组。
 */
class SubjectTracker(
    val width: Int = DEFAULT_WIDTH,
    val height: Int = DEFAULT_HEIGHT,
) {

    enum class Phase {
        IDLE,
        TRACKING,
        LOST,
    }

    /** 归一化（0~1）跟踪框。 */
    data class Box(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val centerX: Float get() = (left + right) * 0.5f
        val centerY: Float get() = (top + bottom) * 0.5f
    }

    data class FrameResult(
        val phase: Phase,
        val box: Box?,
        val score: Float,
        val justLocked: Boolean = false,
        val justLost: Boolean = false,
        val expired: Boolean = false,
    )

    companion object {
        const val DEFAULT_WIDTH = 160
        const val DEFAULT_HEIGHT = 120

        /** 初始模板边长占画面短边的比例。 */
        private const val TEMPLATE_SIDE_FRACTION = 0.22f

        /** 低纹理区域放大后的模板边长比例。 */
        private const val TEMPLATE_SIDE_FRACTION_MAX = 0.25f
        private const val MIN_TEMPLATE_SIDE = 12
        private const val MAX_TEMPLATE_SIDE = 40

        /** 低于该局部标准差视为低纹理，模板放大以纳入更多结构。 */
        private const val LOW_TEXTURE_STD = 9f

        /** 局部搜索半径占模板边长的比例。 */
        private const val SEARCH_RADIUS_FRACTION = 0.6f
        private const val MIN_SEARCH_RADIUS = 5

        /** 局部搜索先粗后精的步长。 */
        private const val COARSE_STEP = 2

        /** 常规匹配接受阈值。 */
        private const val ACCEPT_SCORE = 0.55f

        /** 出镜找回的粗搜阈值。 */
        private const val RECOVER_SCORE = 0.70f

        /** 只有高置信匹配才更新模板，避免被遮挡/背景污染。 */
        private const val TEMPLATE_UPDATE_MIN_SCORE = 0.80f

        /** 模板 EMA 更新系数，取值保守以抑制漂移。 */
        private const val TEMPLATE_EMA_ALPHA = 0.08f

        /** 连续低分帧数达到该值判定目标丢失。 */
        private const val LOST_CONSECUTIVE_FRAMES = 3

        /** 窗口方差下限，平坦区域无法可靠匹配。 */
        private const val MIN_WINDOW_VARIANCE = 4.0
        private const val MIN_TEMPLATE_NORM = 1f

        private const val VELOCITY_SMOOTHING = 0.5f
        private const val MAX_VELOCITY_TEMPLATE_FRACTION = 0.5f

        /** 丢失后持续全帧粗搜的最长时间，超时结束本次追焦。 */
        private const val GIVE_UP_NANOS = 15_000_000_000L

        /** 找回粗搜使用的降采样倍数。 */
        private const val COARSE_DIVISOR = 2
        private const val MIN_COARSE_TEMPLATE_SIDE = 4
    }

    init {
        require(width >= 32 && height >= 32) {
            "SubjectTracker input frame is too small: ${width}x${height}"
        }
        require(width <= 640 && height <= 640) {
            "SubjectTracker input frame is too large: ${width}x${height}"
        }
    }

    // 单帧积分图（sum / sum of squares），用于 O(1) 求窗口均值与方差。
    private val integralSum = LongArray((width + 1) * (height + 1))
    private val integralSquare = LongArray((width + 1) * (height + 1))

    // 全帧粗搜使用的半分辨率缓冲。
    private val coarseWidth = width / COARSE_DIVISOR
    private val coarseHeight = height / COARSE_DIVISOR
    private val coarseGray = ByteArray(coarseWidth * coarseHeight)
    private val coarseIntegralSum = LongArray((coarseWidth + 1) * (coarseHeight + 1))
    private val coarseIntegralSquare = LongArray((coarseWidth + 1) * (coarseHeight + 1))

    private val templateRaw = FloatArray(MAX_TEMPLATE_SIDE * MAX_TEMPLATE_SIDE)
    private val templateCentered = FloatArray(MAX_TEMPLATE_SIDE * MAX_TEMPLATE_SIDE)
    private val coarseTemplateRaw = FloatArray(MAX_TEMPLATE_SIDE * MAX_TEMPLATE_SIDE)
    private val coarseTemplateCentered = FloatArray(MAX_TEMPLATE_SIDE * MAX_TEMPLATE_SIDE)

    private var phase = Phase.IDLE
    private var boxLeft = 0
    private var boxTop = 0
    private var centerX = 0f
    private var centerY = 0f
    private var velocityX = 0f
    private var velocityY = 0f
    private var missCount = 0
    private var lostSinceNanos = 0L

    private var hasPendingLock = false
    private var pendingLockX = 0f
    private var pendingLockY = 0f

    private var templateW = 0
    private var templateH = 0
    private var templateNorm = 0f

    private var coarseTemplateNorm = 0f

    val currentPhase: Phase
        get() = phase

    /** 请求在下一次 [processFrame] 时以归一化坐标锁定新目标。 */
    fun requestLock(normX: Float, normY: Float) {
        if (!normX.isFinite() || !normY.isFinite()) return
        pendingLockX = normX.coerceIn(0f, 1f)
        pendingLockY = normY.coerceIn(0f, 1f)
        hasPendingLock = true
        missCount = 0
        velocityX = 0f
        velocityY = 0f
    }

    fun cancel() {
        hasPendingLock = false
        phase = Phase.IDLE
        missCount = 0
        boxLeft = 0
        boxTop = 0
        templateW = 0
        templateH = 0
        templateNorm = 0f
    }

    /**
     * 处理一帧灰度数据。[gray] 的长度必须等于 width * height。
     * 返回本帧的跟踪结果；[FrameResult.phase] 为 IDLE 时表示当前没有跟踪目标。
     */
    fun processFrame(gray: ByteArray): FrameResult {
        if (gray.size < width * height) {
            return FrameResult(phase, if (phase == Phase.TRACKING) currentBox() else null, 0f)
        }
        if (hasPendingLock) {
            hasPendingLock = false
            return lockAt(gray, pendingLockX, pendingLockY)
        }
        return when (phase) {
            Phase.IDLE -> FrameResult(Phase.IDLE, null, 0f)
            Phase.TRACKING -> {
                buildIntegral(gray)
                trackLocal(gray)
            }

            Phase.LOST -> searchFull(gray)
        }
    }

    private fun lockAt(gray: ByteArray, normX: Float, normY: Float): FrameResult {
        val shortSide = min(width, height)
        var side = (shortSide * TEMPLATE_SIDE_FRACTION).roundToInt()
            .coerceIn(MIN_TEMPLATE_SIDE, min(MAX_TEMPLATE_SIDE, shortSide - 2))
        val lockCenterX = normX * width
        val lockCenterY = normY * height
        if (localStdDev(gray, lockCenterX, lockCenterY, side) < LOW_TEXTURE_STD) {
            side = (shortSide * TEMPLATE_SIDE_FRACTION_MAX).roundToInt()
                .coerceIn(MIN_TEMPLATE_SIDE, min(MAX_TEMPLATE_SIDE, shortSide - 2))
        }
        val tw = side.coerceAtMost(width - 2)
        val th = side.coerceAtMost(height - 2)
        if (tw < MIN_TEMPLATE_SIDE || th < MIN_TEMPLATE_SIDE) {
            phase = Phase.IDLE
            return FrameResult(Phase.IDLE, null, 0f)
        }
        val left = (lockCenterX - tw * 0.5f).roundToInt().coerceIn(0, (width - tw).coerceAtLeast(0))
        val top = (lockCenterY - th * 0.5f).roundToInt().coerceIn(0, (height - th).coerceAtLeast(0))
        if (!captureTemplate(gray, left, top, tw, th)) {
            phase = Phase.IDLE
            return FrameResult(Phase.IDLE, null, 0f)
        }
        phase = Phase.TRACKING
        missCount = 0
        velocityX = 0f
        velocityY = 0f
        boxLeft = left
        boxTop = top
        centerX = left + tw * 0.5f
        centerY = top + th * 0.5f
        return FrameResult(Phase.TRACKING, currentBox(), 1f, justLocked = true)
    }

    private fun trackLocal(gray: ByteArray): FrameResult {
        if (templateNorm < MIN_TEMPLATE_NORM || templateW <= 0 || templateH <= 0) {
            return beginLost(0f)
        }
        val maxLeft = (width - templateW).coerceAtLeast(0)
        val maxTop = (height - templateH).coerceAtLeast(0)
        val predictedX = (centerX + velocityX).coerceIn(0f, width.toFloat())
        val predictedY = (centerY + velocityY).coerceIn(0f, height.toFloat())
        val radiusX = maxOf(MIN_SEARCH_RADIUS, (templateW * SEARCH_RADIUS_FRACTION).roundToInt())
        val radiusY = maxOf(MIN_SEARCH_RADIUS, (templateH * SEARCH_RADIUS_FRACTION).roundToInt())
        val expectedLeft = predictedX - templateW * 0.5f
        val expectedTop = predictedY - templateH * 0.5f
        val minLeft = (expectedLeft - radiusX).roundToInt().coerceIn(0, maxLeft)
        val maxSearchLeft = (expectedLeft + radiusX).roundToInt().coerceIn(0, maxLeft)
        val minTop = (expectedTop - radiusY).roundToInt().coerceIn(0, maxTop)
        val maxSearchTop = (expectedTop + radiusY).roundToInt().coerceIn(0, maxTop)

        var bestScore = -1f
        var bestLeft = boxLeft
        var bestTop = boxTop
        for (left in minLeft..maxSearchLeft step COARSE_STEP) {
            for (top in minTop..maxSearchTop step COARSE_STEP) {
                val score = normalizedCrossCorrelation(
                    pixels = gray,
                    pixelStride = width,
                    integralSum = integralSum,
                    integralSquare = integralSquare,
                    left = left,
                    top = top,
                    tw = templateW,
                    th = templateH,
                    template = templateCentered,
                    templateNormValue = templateNorm,
                )
                if (score > bestScore) {
                    bestScore = score
                    bestLeft = left
                    bestTop = top
                }
            }
        }

        val fineMinLeft = (bestLeft - COARSE_STEP + 1).coerceIn(minLeft, maxLeft)
        val fineMaxLeft = (bestLeft + COARSE_STEP - 1).coerceIn(minLeft, maxLeft)
        val fineMinTop = (bestTop - COARSE_STEP + 1).coerceIn(minTop, maxTop)
        val fineMaxTop = (bestTop + COARSE_STEP - 1).coerceIn(minTop, maxTop)
        for (left in fineMinLeft..fineMaxLeft) {
            for (top in fineMinTop..fineMaxTop) {
                val score = normalizedCrossCorrelation(
                    pixels = gray,
                    pixelStride = width,
                    integralSum = integralSum,
                    integralSquare = integralSquare,
                    left = left,
                    top = top,
                    tw = templateW,
                    th = templateH,
                    template = templateCentered,
                    templateNormValue = templateNorm,
                )
                if (score > bestScore) {
                    bestScore = score
                    bestLeft = left
                    bestTop = top
                }
            }
        }

        if (bestScore < ACCEPT_SCORE) {
            missCount++
            if (missCount >= LOST_CONSECUTIVE_FRAMES) {
                return beginLost(bestScore)
            }
            return FrameResult(Phase.TRACKING, currentBox(), bestScore)
        }

        missCount = 0
        val newCenterX = bestLeft + templateW * 0.5f
        val newCenterY = bestTop + templateH * 0.5f
        val maxVelocity = (templateW * MAX_VELOCITY_TEMPLATE_FRACTION).coerceAtLeast(2f)
        velocityX = ((newCenterX - centerX) * VELOCITY_SMOOTHING).coerceIn(-maxVelocity, maxVelocity)
        velocityY = ((newCenterY - centerY) * VELOCITY_SMOOTHING).coerceIn(-maxVelocity, maxVelocity)
        centerX = newCenterX
        centerY = newCenterY
        boxLeft = bestLeft
        boxTop = bestTop
        if (bestScore >= TEMPLATE_UPDATE_MIN_SCORE) {
            updateTemplateEma(gray, bestLeft, bestTop)
        }
        return FrameResult(Phase.TRACKING, currentBox(), bestScore)
    }

    private fun beginLost(score: Float): FrameResult {
        phase = Phase.LOST
        missCount = 0
        lostSinceNanos = System.nanoTime()
        velocityX = 0f
        velocityY = 0f
        return FrameResult(Phase.LOST, null, score, justLost = true)
    }

    private fun searchFull(gray: ByteArray): FrameResult {
        val now = System.nanoTime()
        if (lostSinceNanos > 0L && now - lostSinceNanos >= GIVE_UP_NANOS) {
            phase = Phase.IDLE
            templateNorm = 0f
            return FrameResult(Phase.IDLE, null, 0f, expired = true)
        }
        if (templateW <= 0 || templateH <= 0) {
            phase = Phase.IDLE
            return FrameResult(Phase.IDLE, null, 0f, expired = true)
        }
        buildCoarseImage(gray)
        val ctw = (templateW / COARSE_DIVISOR).coerceAtLeast(MIN_COARSE_TEMPLATE_SIDE)
        val cth = (templateH / COARSE_DIVISOR).coerceAtLeast(MIN_COARSE_TEMPLATE_SIDE)
        if (ctw >= coarseWidth || cth >= coarseHeight) {
            return FrameResult(Phase.LOST, null, 0f)
        }
        buildCoarseTemplate(ctw, cth)
        if (coarseTemplateNorm < MIN_TEMPLATE_NORM) {
            return FrameResult(Phase.LOST, null, 0f)
        }
        val maxLeft = coarseWidth - ctw
        val maxTop = coarseHeight - cth
        var bestScore = -1f
        var bestLeft = 0
        var bestTop = 0
        for (left in 0..maxLeft) {
            for (top in 0..maxTop) {
                val score = normalizedCrossCorrelation(
                    pixels = coarseGray,
                    pixelStride = coarseWidth,
                    integralSum = coarseIntegralSum,
                    integralSquare = coarseIntegralSquare,
                    left = left,
                    top = top,
                    tw = ctw,
                    th = cth,
                    template = coarseTemplateCentered,
                    templateNormValue = coarseTemplateNorm,
                )
                if (score > bestScore) {
                    bestScore = score
                    bestLeft = left
                    bestTop = top
                }
            }
        }
        if (bestScore < RECOVER_SCORE) {
            return FrameResult(Phase.LOST, null, bestScore)
        }

        val recoveredCenterX = (bestLeft + ctw * 0.5f) * COARSE_DIVISOR
        val recoveredCenterY = (bestTop + cth * 0.5f) * COARSE_DIVISOR
        val relockLeft = (recoveredCenterX - templateW * 0.5f).roundToInt()
            .coerceIn(0, (width - templateW).coerceAtLeast(0))
        val relockTop = (recoveredCenterY - templateH * 0.5f).roundToInt()
            .coerceIn(0, (height - templateH).coerceAtLeast(0))
        val relockW = templateW
        val relockH = templateH
        if (!captureTemplate(gray, relockLeft, relockTop, relockW, relockH)) {
            return FrameResult(Phase.LOST, null, bestScore)
        }
        phase = Phase.TRACKING
        missCount = 0
        velocityX = 0f
        velocityY = 0f
        boxLeft = relockLeft
        boxTop = relockTop
        centerX = relockLeft + relockW * 0.5f
        centerY = relockTop + relockH * 0.5f
        return FrameResult(Phase.TRACKING, currentBox(), bestScore, justLocked = true)
    }

    private fun currentBox(): Box? {
        if (templateW <= 0 || templateH <= 0) return null
        return Box(
            left = (boxLeft.toFloat() / width).coerceIn(0f, 1f),
            top = (boxTop.toFloat() / height).coerceIn(0f, 1f),
            right = ((boxLeft + templateW).toFloat() / width).coerceIn(0f, 1f),
            bottom = ((boxTop + templateH).toFloat() / height).coerceIn(0f, 1f),
        )
    }

    private fun buildIntegral(gray: ByteArray) {
        val stride = width + 1
        for (x in 0..width) {
            integralSum[x] = 0L
            integralSquare[x] = 0L
        }
        for (y in 1..height) {
            var rowSum = 0L
            var rowSquare = 0L
            val base = y * stride
            val previous = (y - 1) * stride
            val source = (y - 1) * width
            for (x in 1..width) {
                val value = gray[source + x - 1].toInt() and 0xFF
                rowSum += value
                rowSquare += value.toLong() * value
                integralSum[base + x] = integralSum[previous + x] + rowSum
                integralSquare[base + x] = integralSquare[previous + x] + rowSquare
            }
        }
    }

    private fun buildCoarseImage(gray: ByteArray) {
        val stride = coarseWidth + 1
        for (x in 0..coarseWidth) {
            coarseIntegralSum[x] = 0L
            coarseIntegralSquare[x] = 0L
        }
        for (cy in 1..coarseHeight) {
            var rowSum = 0L
            var rowSquare = 0L
            val base = cy * stride
            val previous = (cy - 1) * stride
            val sourceRow0 = (cy - 1) * COARSE_DIVISOR * width
            val sourceRow1 = sourceRow0 + width
            for (cx in 1..coarseWidth) {
                val sx = (cx - 1) * COARSE_DIVISOR
                val value = (
                    (gray[sourceRow0 + sx].toInt() and 0xFF) +
                        (gray[sourceRow0 + sx + 1].toInt() and 0xFF) +
                        (gray[sourceRow1 + sx].toInt() and 0xFF) +
                        (gray[sourceRow1 + sx + 1].toInt() and 0xFF)
                    ) shr 2
                coarseGray[(cy - 1) * coarseWidth + (cx - 1)] = value.toByte()
                rowSum += value
                rowSquare += value.toLong() * value
                coarseIntegralSum[base + cx] = coarseIntegralSum[previous + cx] + rowSum
                coarseIntegralSquare[base + cx] = coarseIntegralSquare[previous + cx] + rowSquare
            }
        }
    }

    private fun buildCoarseTemplate(ctw: Int, cth: Int) {
        var sum = 0.0
        for (y in 0 until cth) {
            val sourceRow = y * COARSE_DIVISOR * MAX_TEMPLATE_SIDE
            val destinationRow = y * MAX_TEMPLATE_SIDE
            for (x in 0 until ctw) {
                val value = templateRaw[sourceRow + x * COARSE_DIVISOR]
                coarseTemplateRaw[destinationRow + x] = value
                sum += value
            }
        }
        val count = ctw * cth
        val mean = sum / count
        var norm = 0.0
        for (y in 0 until cth) {
            val row = y * MAX_TEMPLATE_SIDE
            for (x in 0 until ctw) {
                val delta = coarseTemplateRaw[row + x] - mean
                coarseTemplateCentered[row + x] = delta.toFloat()
                norm += delta * delta
            }
        }
        coarseTemplateNorm = sqrt(norm).toFloat()
    }

    private fun captureTemplate(gray: ByteArray, left: Int, top: Int, tw: Int, th: Int): Boolean {
        if (tw <= 0 || th <= 0 || tw > MAX_TEMPLATE_SIDE || th > MAX_TEMPLATE_SIDE) return false
        if (left < 0 || top < 0 || left + tw > width || top + th > height) return false
        var sum = 0.0
        for (y in 0 until th) {
            val sourceRow = (top + y) * width + left
            val destinationRow = y * MAX_TEMPLATE_SIDE
            for (x in 0 until tw) {
                val value = (gray[sourceRow + x].toInt() and 0xFF).toFloat()
                templateRaw[destinationRow + x] = value
                sum += value
            }
        }
        val count = tw * th
        val mean = sum / count
        var norm = 0.0
        for (y in 0 until th) {
            val row = y * MAX_TEMPLATE_SIDE
            for (x in 0 until tw) {
                val delta = templateRaw[row + x] - mean
                templateCentered[row + x] = delta.toFloat()
                norm += delta * delta
            }
        }
        templateW = tw
        templateH = th
        templateNorm = sqrt(norm).toFloat()
        return templateNorm >= MIN_TEMPLATE_NORM
    }

    private fun updateTemplateEma(gray: ByteArray, left: Int, top: Int) {
        if (templateW <= 0 || templateH <= 0) return
        if (left < 0 || top < 0 || left + templateW > width || top + templateH > height) return
        var sum = 0.0
        for (y in 0 until templateH) {
            val sourceRow = (top + y) * width + left
            val row = y * MAX_TEMPLATE_SIDE
            for (x in 0 until templateW) {
                val sampled = (gray[sourceRow + x].toInt() and 0xFF).toFloat()
                val blended = templateRaw[row + x] * (1f - TEMPLATE_EMA_ALPHA) +
                    sampled * TEMPLATE_EMA_ALPHA
                templateRaw[row + x] = blended
                sum += blended
            }
        }
        val count = templateW * templateH
        val mean = sum / count
        var norm = 0.0
        for (y in 0 until templateH) {
            val row = y * MAX_TEMPLATE_SIDE
            for (x in 0 until templateW) {
                val delta = templateRaw[row + x] - mean
                templateCentered[row + x] = delta.toFloat()
                norm += delta * delta
            }
        }
        templateNorm = sqrt(norm).toFloat()
    }

    private fun localStdDev(gray: ByteArray, centerPx: Float, centerPy: Float, side: Int): Float {
        if (side <= 1) return 0f
        val left = (centerPx - side * 0.5f).roundToInt()
            .coerceIn(0, (width - side).coerceAtLeast(0))
        val top = (centerPy - side * 0.5f).roundToInt()
            .coerceIn(0, (height - side).coerceAtLeast(0))
        var sum = 0.0
        var square = 0.0
        for (y in 0 until side) {
            val row = (top + y) * width + left
            for (x in 0 until side) {
                val value = (gray[row + x].toInt() and 0xFF).toDouble()
                sum += value
                square += value * value
            }
        }
        val count = side * side
        val mean = sum / count
        val variance = square / count - mean * mean
        return if (variance <= 0.0) 0f else sqrt(variance).toFloat()
    }

    /**
     * 零均值归一化互相关：窗口均值/方差走积分图，分子对模板做点积。
     * 模板与 [pixels] 的行跨度不同，模板固定使用 MAX_TEMPLATE_SIDE 作为行跨度。
     */
    private fun normalizedCrossCorrelation(
        pixels: ByteArray,
        pixelStride: Int,
        integralSum: LongArray,
        integralSquare: LongArray,
        left: Int,
        top: Int,
        tw: Int,
        th: Int,
        template: FloatArray,
        templateNormValue: Float,
    ): Float {
        if (tw <= 0 || th <= 0) return 0f
        if (templateNormValue < MIN_TEMPLATE_NORM) return 0f
        val integralStride = pixelStride + 1
        val x0 = left
        val y0 = top
        val x1 = left + tw
        val y1 = top + th
        val sum = integralSum[y1 * integralStride + x1] -
            integralSum[y0 * integralStride + x1] -
            integralSum[y1 * integralStride + x0] +
            integralSum[y0 * integralStride + x0]
        val sumSquare = integralSquare[y1 * integralStride + x1] -
            integralSquare[y0 * integralStride + x1] -
            integralSquare[y1 * integralStride + x0] +
            integralSquare[y0 * integralStride + x0]
        val count = tw * th
        val variance = sumSquare.toDouble() - sum.toDouble() * sum.toDouble() / count
        if (variance <= MIN_WINDOW_VARIANCE) return 0f
        var dot = 0.0
        for (y in 0 until th) {
            val rowBase = (top + y) * pixelStride + left
            val templateBase = y * MAX_TEMPLATE_SIDE
            for (x in 0 until tw) {
                dot += (pixels[rowBase + x].toInt() and 0xFF) * template[templateBase + x]
            }
        }
        val denominator = sqrt(variance) * templateNormValue
        if (denominator <= 1e-6) return 0f
        return (dot / denominator).toFloat().coerceIn(-1f, 1f)
    }
}
