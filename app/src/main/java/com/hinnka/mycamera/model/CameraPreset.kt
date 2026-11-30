package com.hinnka.mycamera.model

import androidx.annotation.Keep
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.hinnka.mycamera.camera.AspectRatio
import com.hinnka.mycamera.raw.HncsFilmCurveMode
import com.hinnka.mycamera.raw.HncsRenderIntent
import com.hinnka.mycamera.raw.HncsProfileManager
import com.hinnka.mycamera.raw.LumixPhotoStyle
import com.hinnka.mycamera.raw.CanonPictureStyle
import com.hinnka.mycamera.raw.RawRenderingEngine
import com.hinnka.mycamera.raw.RawDenoiseDefaults
import com.hinnka.mycamera.raw.RawSharpeningDefaults
import com.hinnka.mycamera.raw.RawToneMappingParameters
import com.hinnka.mycamera.raw.RawOutputUpscaleMode
import com.hinnka.mycamera.video.CaptureMode
import kotlin.math.abs

/**
 * 拍摄预设。通用画面参数适用于全部拍摄模式，RAW 参数仅适用于专业模式。
 */
@Keep
data class CameraPreset(
    val id: String,
    val name: String,
    val lutId: String?,
    val colorRecipe: ColorRecipeParams, // 仅保留可烘焙色彩微调
    val effects: EffectParams,          // 独立物理效果
    val aspectRatio: String = AspectRatio.RATIO_4_3.name,
    val ultraHdrGainMapEnabled: Boolean = false,
    val frameId: String? = null,
    // 专业模式参数
    val rawDcpId: String? = null,
    val rawDcpIdsByLens: Map<String, String?> = emptyMap(),
    val rawHncsProfileId: String? = HncsProfileManager.DEFAULT_PROFILE_ID,
    val rawHncsRenderIntent: String = HncsRenderIntent.Standard.assetValue,
    val rawHncsFilmCurveMode: String = HncsFilmCurveMode.Standard.persistedValue,
    val rawRenderingEngine: String = RawRenderingEngine.AdobeCurve.name,
    @SerializedName(CameraPresetJsonCodec.RAW_SHARPENING_KEY)
    val rawMaxSharpening: Float = RawSharpeningDefaults.DEFAULT_STRENGTH,
    val rawMaxNoiseReduction: Float = RawDenoiseDefaults.RAW_MAX_LUMA_STRENGTH,
    val rawMaxChromaNoiseReduction: Float = RawDenoiseDefaults.RAW_MAX_CHROMA_STRENGTH,
    val rawExposureCompensation: Float = 0f,
    val rawHighlightsAdjustment: Float = 0f,
    val rawShadowsAdjustment: Float = 0f,
    val rawBlackPointCorrection: Float = 0f,
    val rawWhitePointCorrection: Float = 0f,
    val rawOppoMasterToneMap: Boolean = false,
    val rawLumixPhotoStyle: String = LumixPhotoStyle.Standard.assetName,
    val rawCanonPictureStyle: String = CanonPictureStyle.Standard.persistedValue,
    val rawCanonExposureCompensationEv: Float = RawToneMappingParameters.CANON_EXPOSURE_COMPENSATION_DEFAULT,
    val rawLumixColorMatchingEnabled: Boolean = true,
    val rawHncsColorMatchingEnabled: Boolean = true,
    val rawCanonUseR5ColorMatrix: Boolean = false,
    val rawLeicaUseM9ColorMatrix: Boolean = false,
    val rawAgxBlackRelativeExposure: Float = RawToneMappingParameters.AGX_BLACK_RELATIVE_EXPOSURE_DEFAULT,
    val rawAgxWhiteRelativeExposure: Float = RawToneMappingParameters.AGX_WHITE_RELATIVE_EXPOSURE_DEFAULT,
    val rawAgxToe: Float = RawToneMappingParameters.AGX_TOE_DEFAULT,
    val rawAgxShoulder: Float = RawToneMappingParameters.AGX_SHOULDER_DEFAULT,
    val rawFilmicBlackRelativeExposure: Float = RawToneMappingParameters.FILMIC_BLACK_RELATIVE_EXPOSURE_DEFAULT,
    val rawFilmicWhiteRelativeExposure: Float = RawToneMappingParameters.FILMIC_WHITE_RELATIVE_EXPOSURE_DEFAULT,
    val rawSpectralFilmStock: String? = null,
    val rawSpectralFilmPrint: String? = null,
    val rawFotufilmDocument: String? = null,
    val rawDROMode: String = "OFF",
    // 专业模式基准色彩校正
    val rawBaselineLutId: String? = null,
    // 是否为内置预设
    val isBuiltIn: Boolean = false,
    val professionalModeOnly: Boolean = false,
    // 拍摄参数快照；null 表示该预设不携带拍摄参数，应用时不干预镜头/变焦/拍摄模式等设置
    val capture: CapturePresetSettings? = null,
) {
    fun isAvailableInMode(isProfessionalMode: Boolean): Boolean = !professionalModeOnly || isProfessionalMode

    fun toJson(): String = gson.toJson(normalizedForPersistence())

    fun withoutLegacyHdf(): CameraPreset {
        return copy(
            colorRecipe = colorRecipe.copy(halation = 0f),
            effects = effects.copy(hdf = 0f)
        )
    }

    fun rawDcpIdForLens(lensId: String?): String? {
        val normalizedLensId = lensId?.takeIf { it.isNotBlank() } ?: return rawDcpId
        return if (rawDcpIdsByLens.containsKey(normalizedLensId)) {
            rawDcpIdsByLens[normalizedLensId]
        } else {
            rawDcpId
        }
    }

    fun hasRawDcpSelection(): Boolean {
        return rawDcpId != null || rawDcpIdsByLens.values.any { it != null }
    }

    /**
     * 返回该预设依赖的全部 LUT 键，包括主 LUT 与专业模式基准色彩校正 LUT。
     */
    fun referencedLutIds(): List<String> {
        return listOfNotNull(
            normalizeLutId(lutId),
            normalizeLutId(rawBaselineLutId),
        ).distinct()
    }

    /** 返回该预设依赖的全部 DCP 键，包括统一 DCP 与镜头覆盖 DCP。 */
    fun referencedDcpIds(): List<String> {
        return buildList {
            rawDcpId?.takeIf { it.isNotBlank() }?.let(::add)
            rawDcpIdsByLens.values.forEach { dcpId ->
                dcpId?.takeIf { it.isNotBlank() }?.let(::add)
            }
        }.distinct()
    }

    /**
     * 将包内资源键替换为导入后实际生成的资源 ID。
     */
    fun withResolvedContentReferences(
        lutIdsBySourceKey: Map<String, String>,
        resolvedFrameId: String?,
        dcpIdsBySourceKey: Map<String, String> = emptyMap(),
    ): CameraPreset {
        fun resolveLut(sourceKey: String?): String? {
            val normalizedKey = normalizeLutId(sourceKey) ?: return null
            return requireNotNull(lutIdsBySourceKey[normalizedKey]) {
                "Missing resolved LUT key: $normalizedKey"
            }
        }

        fun resolveDcp(sourceKey: String?): String? {
            val normalizedKey = sourceKey?.takeIf { it.isNotBlank() } ?: return null
            return requireNotNull(dcpIdsBySourceKey[normalizedKey]) {
                "Missing resolved DCP key: $normalizedKey"
            }
        }

        return copy(
            lutId = resolveLut(lutId),
            frameId = resolvedFrameId,
            rawDcpId = resolveDcp(rawDcpId),
            rawDcpIdsByLens = rawDcpIdsByLens.mapValues { (_, dcpId) -> resolveDcp(dcpId) },
            rawBaselineLutId = resolveLut(rawBaselineLutId),
        )
    }

    /** 预设携带的 AgX / Filmic 曲线参数，其余字段为默认值。 */
    fun rawEngineToneCurve(): RawToneMappingParameters {
        return RawToneMappingParameters.DEFAULT.copy(
            agxBlackRelativeExposure = rawAgxBlackRelativeExposure,
            agxWhiteRelativeExposure = rawAgxWhiteRelativeExposure,
            agxToe = rawAgxToe,
            agxShoulder = rawAgxShoulder,
            filmicBlackRelativeExposure = rawFilmicBlackRelativeExposure,
            filmicWhiteRelativeExposure = rawFilmicWhiteRelativeExposure,
        ).normalized()
    }

    fun normalizedForPersistence(): CameraPreset {
        val normalized = withoutLegacyHdf()
        val engineToneCurve = rawEngineToneCurve()
        return normalized
            .copy(
                colorRecipe = normalized.colorRecipe,
                lutId = normalizeLutId(lutId),
                // 拍摄参数快照必须原样保留，不能被归一化重置掉。
                capture = capture?.normalized(),
                rawDcpId = rawDcpId?.takeIf { it.isNotBlank() },
                rawDcpIdsByLens = normalizeRawDcpIdsByLens(rawDcpIdsByLens),
                rawHncsProfileId = HncsProfileManager.DEFAULT_PROFILE_ID,
                rawHncsRenderIntent = HncsRenderIntent.Standard.assetValue,
                rawHncsFilmCurveMode = HncsFilmCurveMode.fromPersistedValue(
                    rawHncsFilmCurveMode
                ).persistedValue,
                rawMaxSharpening = RawSharpeningDefaults.normalize(rawMaxSharpening),
                rawMaxNoiseReduction = RawDenoiseDefaults.normalize(rawMaxNoiseReduction),
                rawMaxChromaNoiseReduction =
                    RawDenoiseDefaults.normalize(rawMaxChromaNoiseReduction),
                rawExposureCompensation = rawExposureCompensation.coerceIn(-4f, 4f),
                rawHighlightsAdjustment = rawHighlightsAdjustment.coerceIn(-1f, 1f),
                rawShadowsAdjustment = rawShadowsAdjustment.coerceIn(-1f, 1f),
                rawBlackPointCorrection = rawBlackPointCorrection.coerceIn(-1f, 1f),
                rawWhitePointCorrection = rawWhitePointCorrection.coerceIn(-1f, 1f),
                rawOppoMasterToneMap = rawOppoMasterToneMap,
                rawLumixPhotoStyle = LumixPhotoStyle.fromPersistedValue(rawLumixPhotoStyle).assetName,
                rawCanonPictureStyle = CanonPictureStyle.fromPersistedValue(rawCanonPictureStyle).persistedValue,
                rawCanonExposureCompensationEv = RawToneMappingParameters.normalizeCanonExposureCompensation(
                    rawCanonExposureCompensationEv
                ),
                rawAgxBlackRelativeExposure = engineToneCurve.agxBlackRelativeExposure,
                rawAgxWhiteRelativeExposure = engineToneCurve.agxWhiteRelativeExposure,
                rawAgxToe = engineToneCurve.agxToe,
                rawAgxShoulder = engineToneCurve.agxShoulder,
                rawFilmicBlackRelativeExposure = engineToneCurve.filmicBlackRelativeExposure,
                rawFilmicWhiteRelativeExposure = engineToneCurve.filmicWhiteRelativeExposure,
            )
    }

    companion object {
        private val gson = Gson()

        internal fun normalizeLutId(lutId: String?): String? {
            return lutId?.takeIf { it.isNotBlank() && it != "none" }
        }

        internal fun normalizeRawDcpIdsByLens(rawDcpIdsByLens: Map<String, String?>): Map<String, String?> {
            return rawDcpIdsByLens
                .filterKeys { it.isNotBlank() }
                .mapValues { (_, dcpId) -> dcpId?.takeIf { it.isNotBlank() } }
                .toSortedMap()
        }

        /** 小米"传奇一瞬"的两种镜头虚化焦段：35mm 人文 / 75mm 人像（按本机 23mm 主摄折算）。 */
        private const val LEGENDARY_35MM_ZOOM = 35f / 23f
        private const val LEGENDARY_75MM_ZOOM = 75f / 23f

        // 场景默认预设
        val BUILT_IN_PRESETS = listOf(
            CameraPreset(
                id = "builtin_default",
                name = "builtin_default",
                lutId = "standard",
                colorRecipe = ColorRecipeParams.DEFAULT,
                effects = EffectParams.DEFAULT,
                isBuiltIn = true
            ),
            // 徕卡一瞬：复刻 LEICA M9 的 CCD 质感。浓郁色彩 + 压暗高光 + 轻微暗角，
            // 3:2 全画幅画幅与徕卡限定水印，同时默认开启五千万像素。
            CameraPreset(
                id = "builtin_leica_m9_moment",
                name = "builtin_leica_m9_moment",
                lutId = "leica_m9",
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    exposure = -0.18f,
                    contrast = 1.09f,
                    saturation = 1.02f,
                    color = 0.17f,
                    highlights = -0.08f,
                    shadows = 0.07f,
                    primaryRedSaturation = 0.07f,
                    primaryBlueSaturation = 0.05f,
                    masterCurvePoints = floatArrayOf(
                        0.0f, 0.0f, 0.22f, 0.20f, 0.66f, 0.75f, 1.0f, 1.0f
                    )
                ),
                effects = EffectParams.DEFAULT.copy(
                    vignette = -0.22f,
                ),
                aspectRatio = AspectRatio.RATIO_3_2.name,
                frameId = "leica",
                capture = CapturePresetSettings(
                    highRes50Mp = true,
                ),
                isBuiltIn = true
            ),
            // ============ 传奇一瞬（对应小米 18 Pro 系列的三种画质方向）============
            // 官方实现是"多帧 RAW 上传云端由端到端影像大模型处理"。端侧等价物就是 Photon 的
            // Fotufilm 胶片引擎：在 RAW 域做胶片曲线 / 色彩匹配 / 颗粒 / 光晕，而不是在成片上套 LUT。
            // 三个方向固定搭配五千万像素 + HDR+ 多帧，保证拿到最多的原始信息再做胶片建模。
            // 传奇一瞬·黑白胶片：ACROS 100，细腻灰阶、克制的高光滚降。
            CameraPreset(
                id = "builtin_legendary_mono",
                name = "builtin_legendary_mono",
                lutId = null,
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    contrast = 1.06f,
                    saturation = 0f,
                    color = 0f,
                    highlights = -0.06f,
                    shadows = 0.05f,
                    masterCurvePoints = floatArrayOf(
                        0.0f, 0.01f, 0.25f, 0.24f, 0.7f, 0.72f, 1.0f, 0.99f
                    )
                ),
                effects = EffectParams.DEFAULT.copy(
                    vignette = -0.10f,
                    filmGrain = 0.10f,
                ),
                frameId = "time",
                rawRenderingEngine = RawRenderingEngine.Fotufilm.name,
                rawFotufilmDocument = """{"stock":"acros100","paper":"endura-premier"}""",
                capture = CapturePresetSettings(
                    zoomRatio = LEGENDARY_35MM_ZOOM,
                    virtualAperture = 2.0f,
                    highRes50Mp = true,
                    hdrPlusEnabled = true,
                ),
                isBuiltIn = true
            ),
            // 传奇一瞬·传奇 CCD：柯达克罗姆 64 的浓郁发色，暗部实、红绿分明。
            CameraPreset(
                id = "builtin_legendary_ccd",
                name = "builtin_legendary_ccd",
                lutId = null,
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    contrast = 1.10f,
                    saturation = 1.08f,
                    color = 0.16f,
                    highlights = -0.10f,
                    shadows = 0.04f,
                    primaryRedSaturation = 0.06f,
                    primaryBlueSaturation = 0.04f,
                    masterCurvePoints = floatArrayOf(
                        0.0f, 0.0f, 0.24f, 0.21f, 0.68f, 0.74f, 1.0f, 1.0f
                    )
                ),
                effects = EffectParams.DEFAULT.copy(
                    vignette = -0.14f,
                ),
                frameId = "time",
                rawRenderingEngine = RawRenderingEngine.Fotufilm.name,
                rawFotufilmDocument = """{"stock":"kodachrome64","paper":"endura-premier"}""",
                capture = CapturePresetSettings(
                    zoomRatio = LEGENDARY_35MM_ZOOM,
                    virtualAperture = 1.8f,
                    highRes50Mp = true,
                    hdrPlusEnabled = true,
                ),
                isBuiltIn = true
            ),
            // 传奇一瞬·当代经典：Portra 400 的中性肤色与柔和高光，最耐看的一档。
            CameraPreset(
                id = "builtin_legendary_classic",
                name = "builtin_legendary_classic",
                lutId = null,
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    contrast = 1.03f,
                    saturation = 1.02f,
                    highlights = -0.14f,
                    shadows = 0.12f,
                    masterCurvePoints = floatArrayOf(
                        0.0f, 0.02f, 0.25f, 0.24f, 0.7f, 0.73f, 1.0f, 0.99f
                    )
                ),
                effects = EffectParams.DEFAULT.copy(
                    vignette = -0.08f,
                    filmGrain = 0.05f,
                ),
                frameId = "time",
                rawRenderingEngine = RawRenderingEngine.Fotufilm.name,
                rawFotufilmDocument = """{"stock":"portra400","paper":"endura-premier"}""",
                capture = CapturePresetSettings(
                    zoomRatio = LEGENDARY_35MM_ZOOM,
                    virtualAperture = 1.8f,
                    highRes50Mp = true,
                    hdrPlusEnabled = true,
                ),
                isBuiltIn = true
            ),
            // 传奇一瞬·75mm 人像：官方另一档 75mm 镜头虚化，配合 Spécial 大光圈做光学层次。
            CameraPreset(
                id = "builtin_legendary_portrait",
                name = "builtin_legendary_portrait",
                lutId = null,
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    contrast = 1.04f,
                    saturation = 1.04f,
                    temperature = 0.02f,
                    highlights = -0.16f,
                    shadows = 0.10f,
                    primaryRedSaturation = 0.04f,
                    masterCurvePoints = floatArrayOf(
                        0.0f, 0.02f, 0.25f, 0.25f, 0.72f, 0.74f, 1.0f, 0.99f
                    )
                ),
                effects = EffectParams.DEFAULT.copy(
                    vignette = -0.10f,
                    filmGrain = 0.04f,
                ),
                frameId = "time",
                rawRenderingEngine = RawRenderingEngine.Fotufilm.name,
                rawFotufilmDocument = """{"stock":"portra400","paper":"endura-premier"}""",
                capture = CapturePresetSettings(
                    zoomRatio = LEGENDARY_75MM_ZOOM,
                    virtualAperture = 1.4f,
                    highRes50Mp = true,
                    hdrPlusEnabled = true,
                ),
                isBuiltIn = true
            ),
            CameraPreset(
                id = "builtin_cinematic",
                name = "builtin_cinematic",
                lutId = "film_kodak_5207",
                colorRecipe = ColorRecipeParams.DEFAULT,
                effects = EffectParams.DEFAULT,
                frameId = "xpan",
                aspectRatio = AspectRatio.XPAN.name,
                isBuiltIn = true
            ),
            CameraPreset(
                id = "builtin_monochrome",
                name = "builtin_monochrome",
                lutId = "monochrome",
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    contrast = 1.2f,
                    masterCurvePoints = floatArrayOf(0.1f, 0f, 0.9f, 1f),
                ),
                effects = EffectParams.DEFAULT,
                frameId = "black_border",
                isBuiltIn = true
            ),
            CameraPreset(
                id = "builtin_hasselblad_natural",
                name = "builtin_hasselblad_natural",
                lutId = null,
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    masterCurvePoints = floatArrayOf(0f, 0f, 0.33f, 0.28f, 0.65f, 0.70f, 1f, 1f),
                ),
                effects = EffectParams.DEFAULT,
                frameId = "hasselblad",
                rawRenderingEngine = RawRenderingEngine.Hncs.name,
                rawHncsColorMatchingEnabled = false,
                professionalModeOnly = true,
                isBuiltIn = true
            ),
            CameraPreset(
                id = "builtin_classic_film",
                name = "builtin_classic_film",
                lutId = null,
                colorRecipe = ColorRecipeParams.DEFAULT,
                effects = EffectParams.DEFAULT,
                frameId = "time",
                rawRenderingEngine = RawRenderingEngine.Fotufilm.name,
                rawFotufilmDocument = """{"stock":"ultramax400","paper":"endura-premier"}""",
                professionalModeOnly = true,
                isBuiltIn = true
            ),
            CameraPreset(
                id = "builtin_leica_classic",
                name = "builtin_leica_classic",
                lutId = "leica_m9",
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    exposure = -0.25f,
                    contrast = 1.08f,
                    saturation = 0.92f,
                    color = 0.12f,
                    shadows = 0.06f,
                    primaryRedSaturation = 0.05f,
                    primaryBlueSaturation = 0.04f,
                    masterCurvePoints = floatArrayOf(
                        0f, 0f, 0.25f, 0.23f, 0.66f, 0.73f, 1f, 1f
                    )
                ),
                effects = EffectParams.DEFAULT.copy(
                    vignette = -0.18f,
                ),
                frameId = "leica",
                isBuiltIn = true
            ),
            CameraPreset(
                id = "builtin_leica_vivid",
                name = "builtin_leica_vivid",
                lutId = "leica_m9",
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    contrast = 1.14f,
                    saturation = 1.12f,
                    color = 0.18f,
                    clarity = 0.12f,
                    primaryRedSaturation = 0.06f,
                    primaryBlueSaturation = 0.05f
                ),
                effects = EffectParams.DEFAULT.copy(
                    vignette = -0.10f,
                ),
                frameId = "leica",
                isBuiltIn = true
            ),
        )

        fun fromJson(json: String): CameraPreset? = CameraPresetJsonCodec.fromJson(json)

        fun listFromJson(json: String): List<CameraPreset> = CameraPresetJsonCodec.listFromJson(json)

        fun listToJson(list: List<CameraPreset>): String = gson.toJson(list.map { it.normalizedForPersistence() })
    }
}

/**
 * 预设携带的拍摄参数快照。
 *
 * 每个字段为 null 表示该预设不干预该项设置：应用预设时直接跳过，不写入任何默认值。
 */
@Keep
data class CapturePresetSettings(
    /** 目标镜头 cameraId。 */
    val cameraLensId: String? = null,
    /** 等效变焦倍率，5.0 表示 5x。 */
    val zoomRatio: Float? = null,
    /** 拍摄模式，见 [PresetCaptureMode]。 */
    val captureMode: String? = null,
    /** RAW 超分输出算法，见 [RawOutputUpscaleMode]。 */
    val rawOutputUpscaleMode: String? = null,
    /** HDR+（RAW 多帧融合）。 */
    val hdrPlusEnabled: Boolean? = null,
    /** 前置摄像头镜像。 */
    val mirrorFrontCamera: Boolean? = null,
    /** 定时拍摄秒数。 */
    val timerSeconds: Int? = null,
    /** 闪光灯模式，见 [PresetFlashMode]。 */
    val flashMode: String? = null,
    /** 五千万像素高像素输出。 */
    val highRes50Mp: Boolean? = null,
    /** 虚拟大光圈值，0 表示关闭虚化；需要已安装深度模型才会生效。 */
    val virtualAperture: Float? = null,
) {
    /** 是否至少声明了一项设置；全为 null 的快照等同于没有拍摄参数。 */
    fun hasValue(): Boolean =
        cameraLensId != null || zoomRatio != null || captureMode != null ||
            rawOutputUpscaleMode != null || hdrPlusEnabled != null ||
            mirrorFrontCamera != null || timerSeconds != null || flashMode != null ||
            highRes50Mp != null || virtualAperture != null

    /** 归一化为可持久化的取值；没有任何有效项时返回 null。 */
    fun normalized(): CapturePresetSettings? {
        val normalized = copy(
            cameraLensId = cameraLensId?.takeIf { it.isNotBlank() },
            zoomRatio = zoomRatio?.takeIf { it.isFinite() && it > 0f }
                ?.coerceIn(MIN_ZOOM_RATIO, MAX_ZOOM_RATIO),
            captureMode = captureMode?.let { PresetCaptureMode.fromPersistedValue(it)?.persistedValue },
            rawOutputUpscaleMode = rawOutputUpscaleMode?.let { RawOutputUpscaleMode.fromName(it).name },
            timerSeconds = timerSeconds?.coerceIn(0, MAX_TIMER_SECONDS),
            flashMode = flashMode?.let { PresetFlashMode.fromPersistedValue(it)?.persistedValue },
            virtualAperture = virtualAperture?.takeIf { it.isFinite() }
                ?.coerceIn(0f, MAX_VIRTUAL_APERTURE),
        )
        return normalized.takeIf { it.hasValue() }
    }

    /**
     * 当前设置是否满足本快照声明过的项。未声明的项（null）不参与比较，
     * 未携带拍摄参数的预设因此不会被误判为「已修改」。
     */
    fun isSatisfiedBy(current: CapturePresetSettings): Boolean =
        (cameraLensId == null || cameraLensId == current.cameraLensId) &&
            (zoomRatio == null ||
                current.zoomRatio?.let { abs(it - zoomRatio) <= ZOOM_TOLERANCE } == true) &&
            // 拍摄模式不参与「已修改」判定：应用预设本身就会切到预设声明的模式，
            // 用模式差异标记「已修改」会让携带模式的预设（如五千万像素）在其他模式下永远显示 *。
            (rawOutputUpscaleMode == null || rawOutputUpscaleMode == current.rawOutputUpscaleMode) &&
            (hdrPlusEnabled == null || hdrPlusEnabled == current.hdrPlusEnabled) &&
            (mirrorFrontCamera == null || mirrorFrontCamera == current.mirrorFrontCamera) &&
            (timerSeconds == null || timerSeconds == current.timerSeconds) &&
            (flashMode == null || flashMode == current.flashMode) &&
            (highRes50Mp == null || highRes50Mp == current.highRes50Mp) &&
            (virtualAperture == null ||
                current.virtualAperture?.let { abs(it - virtualAperture) <= APERTURE_TOLERANCE } == true)

    companion object {
        const val MIN_ZOOM_RATIO = 0.1f
        const val MAX_ZOOM_RATIO = 200f
        const val MAX_TIMER_SECONDS = 60
        const val ZOOM_TOLERANCE = 0.01f
        const val APERTURE_TOLERANCE = 0.05f
        const val MAX_VIRTUAL_APERTURE = 16f
    }
}

/** 预设可携带的拍摄模式；持久化名是存档格式的一部分，不可修改。 */
@Keep
enum class PresetCaptureMode(val persistedValue: String) {
    PHOTO("PHOTO"),
    PROFESSIONAL("PROFESSIONAL"),
    ULTRA_HIGH_RESOLUTION("ULTRA_HIGH_RESOLUTION"),
    VIDEO("VIDEO");

    val captureMode: CaptureMode
        get() = if (this == VIDEO) CaptureMode.VIDEO else CaptureMode.PHOTO

    /** 超高清是拍照模式上的独立开关，不是独立的 Camera2 拍摄模式。 */
    val ultraHighResolution: Boolean
        get() = this == ULTRA_HIGH_RESOLUTION

    /** 该模式要求的 RAW 开关；null 表示由超高分辨率等能力自行决定。 */
    val useRaw: Boolean?
        get() = when (this) {
            PHOTO -> false
            PROFESSIONAL -> true
            ULTRA_HIGH_RESOLUTION, VIDEO -> null
        }

    companion object {
        fun fromPersistedValue(value: String?): PresetCaptureMode? =
            entries.firstOrNull { it.persistedValue == value || it.name == value }

        /** 从实时相机状态反推当前拍摄模式。 */
        fun fromState(
            captureMode: CaptureMode,
            ultraHighResolution: Boolean,
            useRaw: Boolean,
        ): PresetCaptureMode = when {
            captureMode == CaptureMode.VIDEO -> VIDEO
            ultraHighResolution -> ULTRA_HIGH_RESOLUTION
            useRaw -> PROFESSIONAL
            else -> PHOTO
        }
    }
}

/** 预设可携带的闪光灯模式；stateValue 与 CameraState.flashMode 的取值一致。 */
@Keep
enum class PresetFlashMode(val persistedValue: String, val stateValue: Int) {
    OFF("OFF", 0),
    SINGLE("SINGLE", 1),
    TORCH("TORCH", 2);

    companion object {
        fun fromPersistedValue(value: String?): PresetFlashMode? =
            entries.firstOrNull { it.persistedValue == value || it.name == value }

        fun fromStateValue(value: Int): PresetFlashMode =
            entries.firstOrNull { it.stateValue == value } ?: OFF
    }
}
