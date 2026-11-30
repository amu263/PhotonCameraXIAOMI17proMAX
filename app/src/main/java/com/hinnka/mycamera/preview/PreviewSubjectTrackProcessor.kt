package com.hinnka.mycamera.preview

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import com.hinnka.mycamera.utils.PLog
import java.io.Closeable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 「万物追焦（CyberFocus）」的预览帧处理器。
 *
 * 线程模型与 [PreviewEyeFocusProcessor] 一致：单线程 executor + 丢帧合并 + Closeable。
 * 预览帧由 LutRenderer 采样后经 CameraGLSurfaceView 投递进来；本类负责把帧降采样成灰度，
 * 喂给 [SubjectTracker]，再把归一化跟踪框（UI 帧）和对焦驱动点抛给调用方。
 *
 * 节流策略：
 * - 跟踪本身每帧都跑（约 30Hz），保证框跟得上；
 * - UI 状态推送到 15Hz（66ms），避免高频重组；
 * - 相机对焦区域驱动到 9Hz（110ms），并且只在锁定/找回瞬间请求一次 AF 触发（triggerFocus=true），
 *   其余更新只移动 AF 区域，避免反复触发造成 AF 抖动。
 */
class PreviewSubjectTrackProcessor : Closeable {

    data class TrackState(
        /** 归一化 left/top/right/bottom；null 表示目标暂时不可见（出镜丢失，仍在找回）。 */
        val box: FloatArray?,
        val isTracking: Boolean,
        val confidence: Float,
    )

    private companion object {
        private const val TAG = "SubjectTrack"
        private const val FRAME_WIDTH = SubjectTracker.DEFAULT_WIDTH
        private const val FRAME_HEIGHT = SubjectTracker.DEFAULT_HEIGHT

        /** UI 框刷新间隔（约 15Hz）。 */
        private const val BOX_UI_INTERVAL_MS = 66L

        /** 相机 AF 区域驱动间隔（约 9Hz）。 */
        private const val FOCUS_DRIVE_INTERVAL_MS = 110L
    }

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SubjectTrack").apply {
            priority = Thread.NORM_PRIORITY - 1
        }
    }
    private val frameInFlight = AtomicBoolean(false)
    private val released = AtomicBoolean(false)
    private val trackingGeneration = AtomicInteger(0)
    private val stateLock = Any()

    private var enabled = false
    private var pendingLockX = 0f
    private var pendingLockY = 0f

    @Volatile
    private var pendingTrigger = false

    private var lastDriveElapsedMs = 0L
    private var lastUiEmitElapsedMs = 0L
    private var reportedPhase = SubjectTracker.Phase.IDLE
    private var reportedLost = false

    private val tracker = SubjectTracker()
    private val scratchBitmap = Bitmap.createBitmap(FRAME_WIDTH, FRAME_HEIGHT, Bitmap.Config.ARGB_8888)
    private val scratchCanvas = Canvas(scratchBitmap)
    private val scratchRect = Rect(0, 0, FRAME_WIDTH, FRAME_HEIGHT)
    private val argbBuffer = IntArray(FRAME_WIDTH * FRAME_HEIGHT)
    private val grayBuffer = ByteArray(FRAME_WIDTH * FRAME_HEIGHT)
    private val downscalePaint = Paint().apply {
        isFilterBitmap = true
        isAntiAlias = false
        isDither = false
    }

    /** UI 每帧/节流后的跟踪框状态。 */
    var onTrackState: ((TrackState) -> Unit)? = null

    /** 相机驱动：归一化中心点 + 是否需要触发一次 AF。 */
    var onFocusDrive: ((Float, Float, Boolean) -> Unit)? = null

    /** 目标丢失（可能需要释放点对焦，改回连续对焦继续等主体回来）。 */
    var onTargetLost: (() -> Unit)? = null

    /** 丢失超时，本次追焦结束。 */
    var onTrackingEnded: (() -> Unit)? = null

    var onError: ((Throwable) -> Unit)? = null

    fun startTracking(normX: Float, normY: Float) {
        if (released.get()) return
        if (!normX.isFinite() || !normY.isFinite()) return
        trackingGeneration.incrementAndGet()
        synchronized(stateLock) {
            enabled = true
            pendingLockX = normX.coerceIn(0f, 1f)
            pendingLockY = normY.coerceIn(0f, 1f)
            tracker.requestLock(pendingLockX, pendingLockY)
        }
        pendingTrigger = true
        lastDriveElapsedMs = 0L
        lastUiEmitElapsedMs = 0L
        reportedPhase = SubjectTracker.Phase.IDLE
        reportedLost = false
    }

    fun stopTracking() {
        trackingGeneration.incrementAndGet()
        synchronized(stateLock) {
            enabled = false
            tracker.cancel()
        }
        pendingTrigger = false
        lastDriveElapsedMs = 0L
        lastUiEmitElapsedMs = 0L
        reportedPhase = SubjectTracker.Phase.IDLE
        reportedLost = false
    }

    /**
     * 提交一帧预览图。**本方法接管 bitmap 生命周期**（总是 recycle），返回值只表示是否进入处理队列。
     */
    fun processFrame(frame: EyeFocusPreviewFrame): Boolean {
        val bitmap = frame.bitmap
        if (released.get()) {
            if (!bitmap.isRecycled) bitmap.recycle()
            return false
        }
        val accepted = isEnabled() && frameInFlight.compareAndSet(false, true)
        if (!accepted) {
            if (!bitmap.isRecycled) bitmap.recycle()
            return false
        }
        val generation = trackingGeneration.get()
        try {
            executor.execute {
                try {
                    if (!released.get() && isEnabled() && extractGrayscale(bitmap)) {
                        val result = synchronized(stateLock) {
                            if (enabled) tracker.processFrame(grayBuffer) else null
                        }
                        if (result != null) {
                            handleResult(result, generation)
                        }
                    }
                } catch (error: Throwable) {
                    PLog.e(TAG, "Subject tracking frame failed", error)
                    onError?.invoke(error)
                } finally {
                    if (!bitmap.isRecycled) bitmap.recycle()
                    frameInFlight.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            if (!bitmap.isRecycled) bitmap.recycle()
            frameInFlight.set(false)
            return false
        }
        return true
    }

    override fun close() {
        if (!released.compareAndSet(false, true)) return
        trackingGeneration.incrementAndGet()
        synchronized(stateLock) {
            enabled = false
            tracker.cancel()
        }
        try {
            executor.execute {
                if (!scratchBitmap.isRecycled) scratchBitmap.recycle()
                frameInFlight.set(false)
            }
        } catch (_: RejectedExecutionException) {
            if (!scratchBitmap.isRecycled) scratchBitmap.recycle()
            frameInFlight.set(false)
        } finally {
            executor.shutdown()
        }
    }

    private fun isEnabled(): Boolean = synchronized(stateLock) { enabled }

    private fun extractGrayscale(bitmap: Bitmap): Boolean {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return false
        scratchCanvas.drawBitmap(bitmap, null, scratchRect, downscalePaint)
        scratchBitmap.getPixels(
            argbBuffer,
            0,
            FRAME_WIDTH,
            0,
            0,
            FRAME_WIDTH,
            FRAME_HEIGHT,
        )
        for (index in argbBuffer.indices) {
            val color = argbBuffer[index]
            val red = (color shr 16) and 0xFF
            val green = (color shr 8) and 0xFF
            val blue = color and 0xFF
            grayBuffer[index] = ((red * 77 + green * 151 + blue * 28) shr 8).toByte()
        }
        return true
    }

    private fun handleResult(result: SubjectTracker.FrameResult, generation: Int) {
        if (generation != trackingGeneration.get() || released.get()) return
        if (!isEnabled()) return
        val now = SystemClock.elapsedRealtime()
        val box = result.box
        val normalized = if (box != null) {
            floatArrayOf(box.left, box.top, box.right, box.bottom)
        } else {
            null
        }

        val lost = result.phase == SubjectTracker.Phase.LOST || result.expired
        if (lost && !reportedLost) {
            reportedLost = true
            onTargetLost?.invoke()
        } else if (!lost) {
            reportedLost = false
        }

        // 锁定失败或找回超时都会回到 IDLE：结束本次追焦，避免停留在"没有框的追焦态"。
        if (result.expired || result.phase == SubjectTracker.Phase.IDLE) {
            reportedPhase = SubjectTracker.Phase.IDLE
            onTrackState?.invoke(TrackState(null, false, 0f))
            onTrackingEnded?.invoke()
            return
        }

        val phaseChanged = result.phase != reportedPhase
        if (phaseChanged || now - lastUiEmitElapsedMs >= BOX_UI_INTERVAL_MS) {
            lastUiEmitElapsedMs = now
            reportedPhase = result.phase
            onTrackState?.invoke(TrackState(normalized, true, result.score))
        }

        if (normalized == null) return
        val centerX = (normalized[0] + normalized[2]) * 0.5f
        val centerY = (normalized[1] + normalized[3]) * 0.5f
        val trigger = result.justLocked || pendingTrigger
        if (trigger) {
            pendingTrigger = false
        }
        if (trigger || now - lastDriveElapsedMs >= FOCUS_DRIVE_INTERVAL_MS) {
            lastDriveElapsedMs = now
            onFocusDrive?.invoke(centerX, centerY, trigger)
        }
    }
}
