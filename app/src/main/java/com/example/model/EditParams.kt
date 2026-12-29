package com.example.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.math.abs
import kotlin.math.roundToInt

val AppJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    coerceInputValues = true
}

object AspectModeSerializer : KSerializer<AspectMode> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("AspectMode", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: AspectMode) {
        encoder.encodeString(value.name)
    }

    override fun deserialize(decoder: Decoder): AspectMode {
        return when (decoder.decodeString()) {
            "SCREEN", "RATIO_9_20" -> AspectMode.RATIO_9_20
            "RATIO_9_16" -> AspectMode.RATIO_9_16
            "RATIO_4_5" -> AspectMode.RATIO_4_5
            "RATIO_1_1" -> AspectMode.RATIO_1_1
            "ORIGINAL" -> AspectMode.ORIGINAL
            else -> AspectMode.RATIO_9_20
        }
    }
}

@Serializable(with = AspectModeSerializer::class)
enum class AspectMode {
    RATIO_9_20,
    RATIO_9_16,
    RATIO_4_5,
    RATIO_1_1,
    ORIGINAL
}

@Serializable
enum class VignetteShape {
    OVAL,
    CIRCLE
}

@Serializable
enum class AdjustTarget {
    IMAGE,
    SUBJECT,
    BACKGROUND
}

@Serializable
data class Geometry(
    val aspectMode: AspectMode = AspectMode.RATIO_9_20,
    val isLandscape: Boolean = false,
    val zoom: Float = 1f,
    val panX: Float = 0f,
    val panY: Float = 0f,
    val rotation90: Int = 0,
    val straighten: Float = 0f,
    val flipH: Boolean = false
) {
    fun normalized(): Geometry = copy(
        zoom = zoom.coerceIn(1f, 8f),
        rotation90 = ((rotation90 % 360) + 360) % 360 / 90 * 90,
        straighten = straighten.coerceIn(-45f, 45f)
    )
}

@Serializable
data class VignetteParams(
    val enabled: Boolean = true,
    val shape: VignetteShape = VignetteShape.OVAL,
    val strength: Int = 0,
    val size: Int = 50,
    val feather: Int = 50,
    val roundness: Int = 0,
    val stretch: Int = 0,
    val centerX: Float = 0.50f,
    val centerY: Float = 0.50f,
    val colorArgb: Long = 0xFF000000L
) {
    fun approxEquals(other: VignetteParams): Boolean =
        enabled == other.enabled &&
            shape == other.shape &&
            strength == other.strength &&
            size == other.size &&
            feather == other.feather &&
            roundness == other.roundness &&
            stretch == other.stretch &&
            abs(centerX - other.centerX) < 1e-3f &&
            abs(centerY - other.centerY) < 1e-3f &&
            colorArgb == other.colorArgb
}

@Serializable
data class BlurParams(
    val enabled: Boolean = true,
    val amount: Int = 0,
    val linked: Boolean = true,
    val size: Int = 50,
    val feather: Int = 50
)

@Serializable
data class ToneAdjust(
    val brightness: Int = 0,
    val contrast: Int = 0,
    val shadows: Int = 0,
    val highlights: Int = 0,
    val saturation: Int = 0,
    val warmth: Int = 0
) {
    fun isNeutral(): Boolean =
        brightness == 0 &&
            contrast == 0 &&
            shadows == 0 &&
            highlights == 0 &&
            saturation == 0 &&
            warmth == 0

    companion object {
        val NEUTRAL = ToneAdjust()
    }
}

@Serializable
data class AdjustParams(
    val image: ToneAdjust = ToneAdjust(),
    val subject: ToneAdjust = ToneAdjust(),
    val background: ToneAdjust = ToneAdjust()
) {
    fun forTarget(target: AdjustTarget): ToneAdjust = when (target) {
        AdjustTarget.IMAGE -> image
        AdjustTarget.SUBJECT -> subject
        AdjustTarget.BACKGROUND -> background
    }

    fun withTarget(target: AdjustTarget, value: ToneAdjust): AdjustParams = when (target) {
        AdjustTarget.IMAGE -> copy(image = value)
        AdjustTarget.SUBJECT -> copy(subject = value)
        AdjustTarget.BACKGROUND -> copy(background = value)
    }

    inline fun updateTarget(target: AdjustTarget, transform: (ToneAdjust) -> ToneAdjust): AdjustParams =
        withTarget(target, transform(forTarget(target)))

    fun isNeutral(): Boolean = image.isNeutral() && subject.isNeutral() && background.isNeutral()

    companion object {
        val NEUTRAL = AdjustParams()
    }
}

@Serializable
data class SubjectParams(
    val protectVignette: Boolean = false,
    val protectBlur: Boolean = true,
    val vignetteProtection: Int = 100,
    val blurProtection: Int = 100,
    val edgeSoftness: Int = 30,
    val bgFillColorArgb: Long? = null,
    val edgeShift: Int = 0,
    val edgeCleanup: Int = 60
)

@Serializable
private data class LookSurrogate(
    val vignette: VignetteParams = VignetteParams(),
    val blur: BlurParams = BlurParams(),
    val adjust: AdjustParams = AdjustParams(),
    val subject: SubjectParams = SubjectParams()
)

object LookSerializer : KSerializer<Look> {
    override val descriptor: SerialDescriptor = LookSurrogate.serializer().descriptor

    override fun serialize(encoder: Encoder, value: Look) {
        val surrogate = LookSurrogate(
            vignette = value.vignette,
            blur = value.blur,
            adjust = value.adjust,
            subject = value.subject
        )
        if (encoder is JsonEncoder) {
            encoder.encodeJsonElement(encoder.json.encodeToJsonElement(LookSurrogate.serializer(), surrogate))
        } else {
            encoder.encodeSerializableValue(LookSurrogate.serializer(), surrogate)
        }
    }

    override fun deserialize(decoder: Decoder): Look {
        if (decoder !is JsonDecoder) {
            val s = decoder.decodeSerializableValue(LookSurrogate.serializer())
            return Look(vignette = s.vignette, blur = s.blur, adjust = s.adjust, subject = s.subject)
        }
        val element = decoder.decodeJsonElement()
        val root = element as? JsonObject
            ?: throw SerializationException("Expected JSON object for Look")
        val json = decoder.json

        val vignette = (root["vignette"] as? JsonObject)?.let {
            json.decodeFromJsonElement(VignetteParams.serializer(), it)
        } ?: VignetteParams()

        val blur = (root["blur"] as? JsonObject)?.let {
            json.decodeFromJsonElement(BlurParams.serializer(), it)
        } ?: BlurParams()

        val adjObj = root["adjust"] as? JsonObject
        val hasNestedTargets = adjObj != null && (
            adjObj.containsKey("image") ||
                adjObj.containsKey("subject") ||
                adjObj.containsKey("background")
            )

        val imageTone = when {
            adjObj == null -> ToneAdjust()
            hasNestedTargets -> decodeToneAdjust(adjObj["image"])
            else -> decodeToneAdjust(adjObj)
        }
        val subjectToneFromAdj = if (hasNestedTargets && adjObj.containsKey("subject")) {
            decodeToneAdjust(adjObj["subject"])
        } else {
            null
        }
        val bgToneFromAdj = if (hasNestedTargets && adjObj.containsKey("background")) {
            decodeToneAdjust(adjObj["background"])
        } else {
            null
        }

        val subjObj = root["subject"] as? JsonObject
        val legacyProtection = parseIntOrNormalized(subjObj?.get("protection"))?.coerceIn(0, 100)
        val vignetteProtection = subjObj?.get("vignetteProtection")?.let { parseIntOrNormalized(it) }?.coerceIn(0, 100)
            ?: legacyProtection
            ?: 100
        val blurProtection = subjObj?.get("blurProtection")?.let { parseIntOrNormalized(it) }?.coerceIn(0, 100)
            ?: legacyProtection
            ?: 100

        val subject = SubjectParams(
            protectVignette = (subjObj?.get("protectVignette") as? JsonPrimitive)?.booleanOrNull ?: false,
            protectBlur = (subjObj?.get("protectBlur") as? JsonPrimitive)?.booleanOrNull ?: true,
            vignetteProtection = vignetteProtection,
            blurProtection = blurProtection,
            edgeSoftness = parseIntOrNormalized(subjObj?.get("edgeSoftness"))?.coerceIn(0, 100) ?: 30,
            bgFillColorArgb = (subjObj?.get("bgFillColorArgb") as? JsonPrimitive)?.longOrNull,
            edgeShift = parseIntOrNormalized(subjObj?.get("edgeShift"))?.coerceIn(-100, 100) ?: 0,
            edgeCleanup = parseIntOrNormalized(subjObj?.get("edgeCleanup"))?.coerceIn(0, 100) ?: 60
        )

        val legacySubjBri = parseIntOrNormalized(subjObj?.get("subjectBrightness"))?.coerceIn(-100, 100)
        val legacyBgBri = parseIntOrNormalized(subjObj?.get("bgBrightness"))?.coerceIn(-100, 100)
        val legacyBgSat = parseIntOrNormalized(subjObj?.get("bgSaturation"))?.coerceIn(-100, 100)

        val finalSubjectTone = subjectToneFromAdj ?: if (legacySubjBri != null) {
            ToneAdjust(brightness = legacySubjBri)
        } else {
            ToneAdjust()
        }
        val finalBgTone = bgToneFromAdj ?: if (legacyBgBri != null || legacyBgSat != null) {
            ToneAdjust(
                brightness = legacyBgBri ?: 0,
                saturation = legacyBgSat ?: 0
            )
        } else {
            ToneAdjust()
        }

        return Look(
            vignette = vignette,
            blur = blur,
            adjust = AdjustParams(
                image = imageTone,
                subject = finalSubjectTone,
                background = finalBgTone
            ),
            subject = subject
        )
    }

    private fun decodeToneAdjust(elem: JsonElement?): ToneAdjust {
        val obj = elem as? JsonObject ?: return ToneAdjust()
        return ToneAdjust(
            brightness = parseToneChannel(obj["brightness"]),
            contrast = parseToneChannel(obj["contrast"]),
            shadows = parseToneChannel(obj["shadows"]),
            highlights = parseToneChannel(obj["highlights"]),
            saturation = parseToneChannel(obj["saturation"]),
            warmth = parseToneChannel(obj["warmth"])
        )
    }

    private fun parseToneChannel(elem: JsonElement?): Int =
        (elem as? JsonPrimitive)?.intOrNull?.coerceIn(-100, 100) ?: 0

    private fun parseIntOrNormalized(elem: JsonElement?): Int? {
        val prim = elem as? JsonPrimitive ?: return null
        val content = prim.content
        val hasDecimalOrExp = content.contains('.') || content.contains('e', ignoreCase = true)
        if (hasDecimalOrExp) {
            val f = prim.floatOrNull ?: content.toFloatOrNull() ?: return null
            return if (abs(f) <= 1f) (f * 100f).roundToInt() else f.roundToInt()
        }
        return prim.intOrNull ?: prim.longOrNull?.toInt() ?: content.toIntOrNull()
    }
}

@Serializable(with = LookSerializer::class)
data class Look(
    val vignette: VignetteParams = VignetteParams(),
    val blur: BlurParams = BlurParams(),
    val adjust: AdjustParams = AdjustParams(),
    val subject: SubjectParams = SubjectParams()
) {
    fun approxEquals(other: Look): Boolean =
        vignette.approxEquals(other.vignette) &&
            blur == other.blur &&
            adjust == other.adjust &&
            subject == other.subject

    fun scaledByIntensity(intensity: Int): Look {
        val clamped = intensity.coerceIn(0, 100)
        if (clamped == 100) return this
        val scale = clamped / 100f
        fun scaleTone(t: ToneAdjust): ToneAdjust = ToneAdjust(
            brightness = (t.brightness * scale).roundToInt().coerceIn(-100, 100),
            contrast = (t.contrast * scale).roundToInt().coerceIn(-100, 100),
            shadows = (t.shadows * scale).roundToInt().coerceIn(-100, 100),
            highlights = (t.highlights * scale).roundToInt().coerceIn(-100, 100),
            saturation = (t.saturation * scale).roundToInt().coerceIn(-100, 100),
            warmth = (t.warmth * scale).roundToInt().coerceIn(-100, 100)
        )
        return copy(
            vignette = vignette.copy(
                strength = (vignette.strength * scale).roundToInt().coerceIn(0, 100)
            ),
            blur = blur.copy(
                amount = (blur.amount * scale).roundToInt().coerceIn(0, 100)
            ),
            adjust = AdjustParams(
                image = scaleTone(adjust.image),
                subject = scaleTone(adjust.subject),
                background = scaleTone(adjust.background)
            )
        )
    }

    companion object {
        val NEUTRAL = Look()

        val CLASSIC_OVAL = Look(
            vignette = VignetteParams(
                enabled = true,
                shape = VignetteShape.OVAL,
                strength = 96,
                size = 50,
                feather = 49,
                roundness = 0,
                stretch = 0,
                centerX = 0.50f,
                centerY = 0.48f,
                colorArgb = 0xFF000000L
            ),
            blur = BlurParams(
                amount = 0,
                linked = true,
                size = 50,
                feather = 50
            ),
            adjust = AdjustParams(
                image = ToneAdjust(shadows = -58)
            ),
            subject = SubjectParams()
        )
    }
}

@Serializable
data class EditParams(
    val schemaVersion: Int = 1,
    val geometry: Geometry = Geometry(),
    val look: Look = Look.NEUTRAL,
    val myEditLook: Look? = null,
    val presetIntensity: Int = 100
) {
    fun withLook(newLook: Look): EditParams = copy(look = newLook)
    fun withGeometry(newGeometry: Geometry): EditParams = copy(geometry = newGeometry)
}

@Serializable
data class Preset(
    val id: String,
    val name: String,
    val isBuiltIn: Boolean = false,
    val look: Look
)

@Serializable
data class PresetsFile(
    val schemaVersion: Int = 1,
    val presets: List<Preset> = emptyList()
)

@Serializable
data class SharedPresetFile(
    val schemaVersion: Int = 1,
    val format: String = SHARE_FORMAT_ID,
    val name: String,
    val look: Look
) {
    companion object {
        const val SHARE_FORMAT_ID = "vignette_wall_preset"
        const val FILE_EXTENSION = "vwpreset"
    }
}

object BuiltInPresets {
    val NONE = Preset(
        id = "builtin_none",
        name = "None",
        isBuiltIn = true,
        look = Look.NEUTRAL
    )

    val CLASSIC_OVAL = Preset(
        id = "builtin_classic_oval",
        name = "Classic Oval",
        isBuiltIn = true,
        look = Look.CLASSIC_OVAL
    )

    val SOFT_FADE = Preset(
        id = "builtin_soft_fade",
        name = "Soft Fade",
        isBuiltIn = true,
        look = Look.NEUTRAL.copy(
            vignette = Look.NEUTRAL.vignette.copy(
                strength = 70,
                size = 60,
                feather = 70
            ),
            adjust = AdjustParams(image = ToneAdjust(shadows = -20))
        )
    )

    val SPOTLIGHT = Preset(
        id = "builtin_spotlight",
        name = "Spotlight",
        isBuiltIn = true,
        look = Look.NEUTRAL.copy(
            vignette = Look.NEUTRAL.vignette.copy(
                strength = 100,
                size = 35,
                feather = 35
            ),
            adjust = AdjustParams(image = ToneAdjust(shadows = -30))
        )
    )

    val DREAMY = Preset(
        id = "builtin_dreamy",
        name = "Dreamy",
        isBuiltIn = true,
        look = Look.NEUTRAL.copy(
            vignette = Look.NEUTRAL.vignette.copy(
                strength = 40,
                size = 55,
                feather = 80
            ),
            blur = Look.NEUTRAL.blur.copy(
                amount = 45,
                linked = true
            )
        )
    )

    val CLEAN_BLUR = Preset(
        id = "builtin_clean_blur",
        name = "Clean Blur",
        isBuiltIn = true,
        look = Look.NEUTRAL.copy(
            vignette = Look.NEUTRAL.vignette.copy(
                enabled = false,
                strength = 0
            ),
            blur = BlurParams(
                amount = 55,
                linked = false,
                size = 45,
                feather = 60
            )
        )
    )

    val WHITE_FADE = Preset(
        id = "builtin_white_fade",
        name = "White Fade",
        isBuiltIn = true,
        look = Look.NEUTRAL.copy(
            vignette = Look.NEUTRAL.vignette.copy(
                strength = 85,
                size = 55,
                feather = 60,
                colorArgb = 0xFFFFFFFFL
            ),
            adjust = AdjustParams(image = ToneAdjust(brightness = 10))
        )
    )

    val ISOLATE = Preset(
        id = "builtin_isolate",
        name = "Isolate",
        isBuiltIn = true,
        look = Look.NEUTRAL.copy(
            vignette = Look.NEUTRAL.vignette.copy(
                enabled = false,
                strength = 0
            ),
            adjust = AdjustParams(background = ToneAdjust(brightness = -100)),
            subject = Look.NEUTRAL.subject.copy(
                edgeSoftness = 20,
                edgeCleanup = 80
            )
        )
    )

    val DIM_BACKGROUND = Preset(
        id = "builtin_dim_background",
        name = "Dim background",
        isBuiltIn = true,
        look = Look.NEUTRAL.copy(
            adjust = AdjustParams(background = ToneAdjust(brightness = -60, saturation = -40)),
            subject = Look.NEUTRAL.subject.copy(
                edgeCleanup = 60
            )
        )
    )

    val ALL: List<Preset> = listOf(
        NONE,
        CLASSIC_OVAL,
        SOFT_FADE,
        SPOTLIGHT,
        DREAMY,
        CLEAN_BLUR,
        WHITE_FADE,
        ISOLATE,
        DIM_BACKGROUND
    )
}

@Serializable
data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
}

@Serializable
data class NormalizedPoint(
    val x: Float,
    val y: Float
)

@Serializable
data class ProjectMeta(
    val schemaVersion: Int = 1,
    val id: String,
    val createdAt: Long,
    val updatedAt: Long,
    val sourceWidth: Int = 0,
    val sourceHeight: Int = 0,
    val faceBoxes: List<NormalizedRect> = emptyList(),
    val subjectCentroid: NormalizedPoint? = null,
    val hasMask: Boolean = false,
    val maskAttempted: Boolean = false,
    val appliedPresetId: String? = null
)
