package com.hinnka.mycamera.camera

import android.os.Build

/** Viewfinder input for standard RAW photo sessions. */
enum class RawPreviewStream {
    RAW,
    YUV;

    companion object {
        /**
         * 默认取景来源。
         *
         * 这些机型的 HAL 在 RAW 预览路径上每帧都要做一次全尺寸去马赛克，取景会明显拖影、掉帧；
         * 而 RAW 采集并不依赖 RAW 预览，所以默认走 YUV，用户仍可在设置里手动切回 RAW。
         */
        private val yuvPreviewModels = setOf("M2011K2C", "2509FPN0BC", "2509FPN0BG", "2509FPN0BI")

        val deviceDefault: RawPreviewStream
            get() = if (yuvPreviewModels.any { it.equals(Build.MODEL?.trim(), ignoreCase = true) }) {
                YUV
            } else {
                RAW
            }
    }
}
