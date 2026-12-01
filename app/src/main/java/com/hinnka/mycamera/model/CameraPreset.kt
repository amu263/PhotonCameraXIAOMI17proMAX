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
                capture = CapturePresetSettings(
                    // 默认预设不启用深度虚化，避免误虚。
                    virtualAperture = 0f,
                ),
                isBuiltIn = true
            ),
            // ===== 徕卡一瞬（LEICA MOMENT）=====
            // 肤色优先的徕卡观感：LUT 降强度保留胶片味，再用 skin/red/orange 色带把肤色拉回
            // 白皙细腻；同时抬高曝光、压掉暗部雾化。五千万像素由超分输出，靠 RAW 锐化补偿。
            CameraPreset(
                id = "builtin_leica_m9_moment",
                name = "builtin_leica_m9_moment",
                lutId = "leica_m9",
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    lutIntensity = 0.55f,
                    exposure = 0.18f,
                    contrast = 1.03f,
                    saturation = 1.02f,
                    temperature = -0.06f,
                    tint = -0.02f,
                    highlights = -0.06f,
                    shadows = 0.02f,
                    clarity = 0.08f,
                    sharpness = 0.06f,
                    skinHue = 0.04f,
                    skinChroma = -0.12f,
                    skinLightness = 0.16f,
                    redChroma = -0.12f,
                    redLightness = 0.06f,
                    orangeChroma = -0.08f,
                    orangeLightness = 0.10f,
                    primaryRedSaturation = -0.06f,
                    masterCurvePoints = floatArrayOf(
                        0.0f, 0.01f, 0.30f, 0.33f, 0.72f, 0.76f, 1.0f, 1.0f
                    )
                ),
                effects = EffectParams.DEFAULT.copy(
                    vignette = -0.06f,
                ),
                aspectRatio = AspectRatio.RATIO_3_2.name,
                frameId = "leica_moment",
                rawMaxSharpening = 1.20f,
                // 保留皮肤纹理：亮度降噪压到极低，靠色度降噪控彩噪。
                rawMaxNoiseReduction = 0.15f,
                rawMaxChromaNoiseReduction = 0.55f,
                capture = CapturePresetSettings(
                    captureMode = PresetCaptureMode.PHOTO.persistedValue,
                    highRes50Mp = true,
                    // 非 AI 上采样，避免塑料感；关闭 HDR+ 多帧，避免细节被帧间平均抹平。
                    rawOutputUpscaleMode = "LANCZOS3",
                    hdrPlusEnabled = false,
                    // 默认不启用深度虚化，避免误虚。
                    virtualAperture = 0f,
                ),
                isBuiltIn = true
            ),
            // 徕卡一瞬·黑白：M3 + MONOPAN 50 的细腻灰阶。
            CameraPreset(
                id = "builtin_leica_moment_mono",
                name = "builtin_leica_moment_mono",
                lutId = "monochrome",
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    lutIntensity = 0.85f,
                    exposure = 0.20f,
                    contrast = 1.06f,
                    saturation = 0f,
                    highlights = -0.05f,
                    shadows = 0.04f,
                    clarity = 0.06f,
                    skinLightness = 0.10f,
                    masterCurvePoints = floatArrayOf(
                        0.0f, 0.01f, 0.28f, 0.27f, 0.74f, 0.76f, 1.0f, 1.0f
                    )
                ),
                effects = EffectParams.DEFAULT.copy(
                    vignette = -0.10f,
                    filmGrain = 0.08f,
                ),
                aspectRatio = AspectRatio.RATIO_3_2.name,
                frameId = "leica_moment",
                rawMaxSharpening = 1.15f,
                rawMaxNoiseReduction = 0.15f,
                rawMaxChromaNoiseReduction = 0.55f,
                capture = CapturePresetSettings(
                    captureMode = PresetCaptureMode.PHOTO.persistedValue,
                    highRes50Mp = true,
                    // 非 AI 上采样，避免塑料感；关闭 HDR+ 多帧，避免细节被帧间平均抹平。
                    rawOutputUpscaleMode = "LANCZOS3",
                    hdrPlusEnabled = false,
                    virtualAperture = 0f,
                ),
                isBuiltIn = true
            ),
            // ===== 传奇一瞬（LEGENDARY MOMENT）=====
            // 传奇一瞬·黑白胶片：柔和灰阶、轻微颗粒。
            CameraPreset(
                id = "builtin_legendary_mono",
                name = "builtin_legendary_mono",
                lutId = "monochrome",
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    lutIntensity = 0.80f,
                    exposure = 0.12f,
                    contrast = 1.03f,
                    saturation = 0f,
                    highlights = -0.04f,
                    shadows = 0.05f,
                    skinLightness = 0.08f,
                    masterCurvePoints = floatArrayOf(
                        0.0f, 0.02f, 0.30f, 0.30f, 0.74f, 0.75f, 1.0f, 0.99f
                    )
                ),
                effects = EffectParams.DEFAULT.copy(
                    vignette = -0.05f,
                    filmGrain = 0.06f,
                ),
                frameId = "legendary_moment",
                rawMaxSharpening = 1.15f,
                rawMaxNoiseReduction = 0.15f,
                rawMaxChromaNoiseReduction = 0.55f,
                capture = CapturePresetSettings(
                    captureMode = PresetCaptureMode.PHOTO.persistedValue,
                    highRes50Mp = true,
                    // 非 AI 上采样，避免塑料感；关闭 HDR+ 多帧，避免细节被帧间平均抹平。
                    rawOutputUpscaleMode = "LANCZOS3",
                    hdrPlusEnabled = false,
                    virtualAperture = 0f,
                ),
                isBuiltIn = true
            ),
            // 传奇一瞬·传奇 CCD：正片式的浓艳发色，但把红/橙收住，肤色不烧。
            CameraPreset(
                id = "builtin_legendary_ccd",
                name = "builtin_legendary_ccd",
                lutId = "ricoh_positive",
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    lutIntensity = 0.50f,
                    exposure = 0.16f,
                    contrast = 1.02f,
                    saturation = 1.03f,
                    temperature = -0.05f,
                    highlights = -0.05f,
                    clarity = 0.06f,
                    skinChroma = -0.12f,
                    skinLightness = 0.14f,
                    redChroma = -0.10f,
                    orangeChroma = -0.06f,
                    orangeLightness = 0.08f,
                    masterCurvePoints = floatArrayOf(
                        0.0f, 0.01f, 0.30f, 0.32f, 0.72f, 0.75f, 1.0f, 1.0f
                    )
                ),
                effects = EffectParams.DEFAULT.copy(
                    vignette = -0.06f,
                ),
                frameId = "legendary_moment",
                rawMaxSharpening = 1.20f,
                // 保留皮肤纹理：亮度降噪压到极低，靠色度降噪控彩噪。
                rawMaxNoiseReduction = 0.15f,
                rawMaxChromaNoiseReduction = 0.55f,
                capture = CapturePresetSettings(
                    captureMode = PresetCaptureMode.PHOTO.persistedValue,
                    highRes50Mp = true,
                    // 非 AI 上采样，避免塑料感；关闭 HDR+ 多帧，避免细节被帧间平均抹平。
                    rawOutputUpscaleMode = "LANCZOS3",
                    hdrPlusEnabled = false,
                    virtualAperture = 0f,
                ),
                isBuiltIn = true
            ),
            // 传奇一瞬·当代经典：中性发色、柔和高光，最耐看的一档。
            CameraPreset(
                id = "builtin_legendary_classic",
                name = "builtin_legendary_classic",
                lutId = "standard",
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    lutIntensity = 1.0f,
                    exposure = 0.20f,
                    contrast = 1.01f,
                    saturation = 1.00f,
                    temperature = -0.04f,
                    highlights = -0.06f,
                    shadows = 0.03f,
                    clarity = 0.05f,
                    skinChroma = -0.08f,
                    skinLightness = 0.12f,
                    redChroma = -0.06f,
                    masterCurvePoints = floatArrayOf(
                        0.0f, 0.01f, 0.30f, 0.32f, 0.74f, 0.76f, 1.0f, 1.0f
                    )
                ),
                effects = EffectParams.DEFAULT.copy(
                    vignette = -0.04f,
                    filmGrain = 0.03f,
                ),
                frameId = "legendary_moment",
                rawMaxSharpening = 1.20f,
                rawMaxNoiseReduction = 0.15f,
                rawMaxChromaNoiseReduction = 0.55f,
                capture = CapturePresetSettings(
                    captureMode = PresetCaptureMode.PHOTO.persistedValue,
                    highRes50Mp = true,
                    // 非 AI 上采样，避免塑料感；关闭 HDR+ 多帧，避免细节被帧间平均抹平。
                    rawOutputUpscaleMode = "LANCZOS3",
                    hdrPlusEnabled = false,
                    virtualAperture = 0f,
                ),
                isBuiltIn = true
            ),
            // 传奇一瞬·人像：肤色白皙优先，红橙两带整体收敛，轻微提亮。
            CameraPreset(
                id = "builtin_legendary_portrait",
                name = "builtin_legendary_portrait",
                lutId = "canon_portrait",
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    lutIntensity = 0.60f,
                    exposure = 0.20f,
                    contrast = 1.00f,
                    saturation = 1.00f,
                    temperature = -0.05f,
                    highlights = -0.08f,
                    shadows = 0.02f,
                    clarity = 0.04f,
                    sharpness = 0.04f,
                    skinChroma = -0.14f,
                    skinLightness = 0.18f,
                    redChroma = -0.10f,
                    redLightness = 0.05f,
                    orangeLightness = 0.12f,
                    masterCurvePoints = floatArrayOf(
                        0.0f, 0.02f, 0.30f, 0.33f, 0.74f, 0.77f, 1.0f, 1.0f
                    )
                ),
                effects = EffectParams.DEFAULT.copy(
                    vignette = -0.04f,
                ),
                frameId = "legendary_moment",
                rawMaxSharpening = 1.15f,
                rawMaxNoiseReduction = 0.15f,
                rawMaxChromaNoiseReduction = 0.55f,
                capture = CapturePresetSettings(
                    captureMode = PresetCaptureMode.PHOTO.persistedValue,
                    highRes50Mp = true,
                    // 非 AI 上采样，避免塑料感；关闭 HDR+ 多帧，避免细节被帧间平均抹平。
                    rawOutputUpscaleMode = "LANCZOS3",
                    hdrPlusEnabled = false,
                    virtualAperture = 0f,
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
