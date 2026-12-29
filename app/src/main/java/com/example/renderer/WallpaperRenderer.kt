package com.example.renderer

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.ColorSpace
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.util.Log
import com.example.math.GeometryMath
import com.example.math.Mat3
import com.example.math.SliderMath
import com.example.model.EditParams

/**
 * Single source of truth AGSL shader renderer used for both live Compose preview and offscreen export.
 */
object WallpaperRenderer {

    const val AGSL_SHADER: String = """
        uniform shader uSource;
        uniform shader uBlurred;
        uniform shader uMask;
        uniform shader uBgColor;

        uniform float2 uResolution;
        uniform float2 uSourceSize;
        uniform float2 uBlurredSize;
        uniform float2 uMaskSize;
        uniform float2 uBgColorSize;

        uniform float3x3 uSourceMatrix;
        uniform float3x3 uMaskMatrix;

        uniform float uHasMask;
        uniform float uShowMaskOverlay;
        uniform float uCompareOriginal;
        uniform float uHasBlurTexture;
        uniform float uHasBgTexture;

        uniform float uVigEnabled;
        uniform float uVigCircle;
        uniform float uVigStrength;
        uniform float uVigMid;
        uniform float uVigFeather;
        uniform float uVigRoundnessN;
        uniform float uVigStretchFactor;
        uniform float2 uVigCenter;
        uniform float3 uVigColor;

        uniform float uBlurAmount;
        uniform float uBlurLinked;
        uniform float uBlurMid;
        uniform float uBlurFeather;

        uniform float uBrightness;
        uniform float uContrast;
        uniform float uShadows;
        uniform float uHighlights;
        uniform float uSaturation;
        uniform float uWarmth;

        uniform float uProtectVig;
        uniform float uProtectBlur;
        uniform float uVigProtection;
        uniform float uBlurProtection;

        uniform float uSubjBrightness;
        uniform float uSubjContrast;
        uniform float uSubjShadows;
        uniform float uSubjHighlights;
        uniform float uSubjSaturation;
        uniform float uSubjWarmth;

        uniform float uBgBrightness;
        uniform float uBgContrast;
        uniform float uBgShadows;
        uniform float uBgHighlights;
        uniform float uBgSaturation;
        uniform float uBgWarmth;

        uniform float uHasBgFill;
        uniform float3 uBgFillColor;
        uniform float uEdgeCleanup;
        uniform float uDitherEnabled;

        float luma(float3 c) {
            return 0.2126 * c.r + 0.7152 * c.g + 0.0722 * c.b;
        }

        float vignetteDist(float2 uv, float2 res, float2 center, float circleMode, float stretchFactor, float roundN) {
            float rx = res.x * 0.5;
            float ry = res.y * 0.5;
            if (circleMode > 0.5) {
                float rc = sqrt(res.x * res.y) * 0.5;
                rx = rc;
                ry = rc;
            }
            rx = rx * stretchFactor;
            ry = ry / max(stretchFactor, 1e-6);

            float dx = abs((uv.x - center.x) * res.x / max(rx, 1e-6));
            float dy = abs((uv.y - center.y) * res.y / max(ry, 1e-6));
            float k = max(dx, dy);
            if (k <= 1e-7) {
                return 0.0;
            }
            float ax = max(dx / k, 1e-6);
            float ay = max(dy / k, 1e-6);
            float sum = pow(ax, roundN) + pow(ay, roundN);
            return k * pow(max(sum, 1e-6), 1.0 / roundN);
        }

        float smoothstepRange(float edge0, float edge1, float x) {
            float span = edge1 - edge0;
            if (abs(span) < 1e-6) {
                return x >= edge1 ? 1.0 : 0.0;
            }
            float t = clamp((x - edge0) / span, 0.0, 1.0);
            return t * t * (3.0 - 2.0 * t);
        }

        float3 applyTone(
            float3 rgb,
            float br,
            float con,
            float shd,
            float hi,
            float sat,
            float warm
        ) {
            if (abs(br) <= 1e-5 && abs(con) <= 1e-5 && abs(shd) <= 1e-5 &&
                abs(hi) <= 1e-5 && abs(sat) <= 1e-5 && abs(warm) <= 1e-5) {
                return rgb;
            }
            float r = rgb.r;
            float g = rgb.g;
            float b = rgb.b;

            if (abs(br) > 1e-5) {
                float expVal = pow(2.0, -0.8 * br);
                r = pow(max(r, 1e-6), expVal);
                g = pow(max(g, 1e-6), expVal);
                b = pow(max(b, 1e-6), expVal);
                if (br < 0.0) {
                    float k = 1.0 - smoothstepRange(0.6, 1.0, -br);
                    r *= k;
                    g *= k;
                    b *= k;
                } else {
                    float k = smoothstepRange(0.6, 1.0, br);
                    r = mix(r, 1.0, k);
                    g = mix(g, 1.0, k);
                    b = mix(b, 1.0, k);
                }
            }

            if (abs(con) > 1e-5) {
                if (con > 0.0) {
                    r = mix(r, smoothstepRange(0.0, 1.0, r), con);
                    g = mix(g, smoothstepRange(0.0, 1.0, g), con);
                    b = mix(b, smoothstepRange(0.0, 1.0, b), con);
                } else {
                    float t = -0.5 * con;
                    r = mix(r, 0.5, t);
                    g = mix(g, 0.5, t);
                    b = mix(b, 0.5, t);
                }
            }

            if (abs(shd) > 1e-5) {
                float y = luma(float3(r, g, b));
                float factor = 1.0 + 0.6 * shd * (1.0 - smoothstepRange(0.0, 0.45, y));
                r *= factor;
                g *= factor;
                b *= factor;
            }

            if (abs(hi) > 1e-5) {
                float y = luma(float3(r, g, b));
                if (y >= 0.001) {
                    float target = hi > 0.0 ? (1.0 - y) : y;
                    float yp = y + 0.35 * hi * smoothstepRange(0.55, 1.0, y) * target;
                    float ratio = yp / y;
                    r *= ratio;
                    g *= ratio;
                    b *= ratio;
                }
            }

            if (abs(sat) > 1e-5) {
                float y = luma(float3(r, g, b));
                float mult = 1.0 + sat;
                r = y + (r - y) * mult;
                g = y + (g - y) * mult;
                b = y + (b - y) * mult;
            }

            if (abs(warm) > 1e-5) {
                r *= 1.0 + 0.08 * warm;
                b *= 1.0 - 0.08 * warm;
            }

            return clamp(float3(r, g, b), 0.0, 1.0);
        }

        float hash01(float2 p) {
            float3 p3 = fract(float3(p.xyx) * 0.1031);
            p3 += dot(p3, p3.yzx + 33.33);
            return fract((p3.x + p3.y) * p3.z);
        }

        float4 main(float2 fragCoord) {
            float2 res = max(uResolution, float2(1.0));
            float2 uv = fragCoord / res;

            float3 srcHom = uSourceMatrix * float3(uv, 1.0);
            float2 srcUv = srcHom.xy;

            float3 maskHom = uMaskMatrix * float3(uv, 1.0);
            float2 maskUv = maskHom.xy;

            float3 sharp = float3(uSource.eval(srcUv * uSourceSize).rgb);
            float maskVal = 0.0;
            if (uHasMask > 0.5) {
                maskVal = clamp(float(uMask.eval(maskUv * uMaskSize).r), 0.0, 1.0);
            }

            if (uCompareOriginal > 0.5) {
                if (abs(uShowMaskOverlay) > 0.001 && uHasMask > 0.5) {
                    float overlayArea = (uShowMaskOverlay < 0.0) ? (1.0 - maskVal) : maskVal;
                    float overlayStrength = clamp(abs(uShowMaskOverlay), 0.0, 1.0) * 0.5 * overlayArea;
                    sharp = mix(sharp, float3(1.0, 0.15, 0.15), overlayStrength);
                }
                return float4(float3(sharp), 1.0);
            }

            // 1 & 2. Sample sharp + blurred and mix by blur mask
            float3 color = sharp;
            float rVal = vignetteDist(uv, res, uVigCenter, uVigCircle, uVigStretchFactor, uVigRoundnessN);
            float d = smoothstepRange(uVigMid - uVigFeather * 0.5, uVigMid + uVigFeather * 0.5, rVal);

            if (uBlurAmount > 0.0 && uHasBlurTexture > 0.5) {
                float3 blurred = float3(uBlurred.eval(maskUv * uBlurredSize).rgb);
                float dBlur = d;
                if (uBlurLinked < 0.5) {
                    dBlur = smoothstepRange(uBlurMid - uBlurFeather * 0.5, uBlurMid + uBlurFeather * 0.5, rVal);
                }
                float blurMix = clamp(dBlur * (1.0 - uProtectBlur * uBlurProtection * maskVal), 0.0, 1.0);
                color = mix(sharp, blurred, blurMix);
            }

            // 3. Global image adjustment: A = Adj(I, image)
            float3 imgA = applyTone(color, uBrightness, uContrast, uShadows, uHighlights, uSaturation, uWarmth);
            color = imgA;

            // 4. Subject / background composite + edge decontamination (skipped if no mask or both neutral)
            if (uHasMask > 0.5) {
                bool hasSubjEdit = abs(uSubjBrightness) > 1e-5 || abs(uSubjContrast) > 1e-5 ||
                    abs(uSubjShadows) > 1e-5 || abs(uSubjHighlights) > 1e-5 ||
                    abs(uSubjSaturation) > 1e-5 || abs(uSubjWarmth) > 1e-5;
                bool hasBgEdit = uHasBgFill > 0.5 || abs(uBgBrightness) > 1e-5 ||
                    abs(uBgContrast) > 1e-5 || abs(uBgShadows) > 1e-5 ||
                    abs(uBgHighlights) > 1e-5 || abs(uBgSaturation) > 1e-5 ||
                    abs(uBgWarmth) > 1e-5;

                if (hasSubjEdit || hasBgEdit) {
                    float3 fgIn = imgA;
                    if (hasBgEdit && uEdgeCleanup > 0.0 && maskVal > 0.02 && maskVal < 0.98) {
                        float3 bgEstRaw = (uHasBgTexture > 0.5)
                            ? float3(uBgColor.eval(maskUv * uBgColorSize).rgb)
                            : sharp;
                        float3 bgEstA = applyTone(bgEstRaw, uBrightness, uContrast, uShadows, uHighlights, uSaturation, uWarmth);
                        float3 decontam = clamp((imgA - (1.0 - maskVal) * bgEstA) / maskVal, 0.0, 1.0);
                        fgIn = mix(imgA, decontam, uEdgeCleanup);
                    }

                    float3 subjS = hasSubjEdit
                        ? applyTone(fgIn, uSubjBrightness, uSubjContrast, uSubjShadows, uSubjHighlights, uSubjSaturation, uSubjWarmth)
                        : fgIn;

                    float3 bgB = imgA;
                    if (uHasBgFill > 0.5) {
                        bgB = uBgFillColor;
                    } else if (hasBgEdit) {
                        bgB = applyTone(imgA, uBgBrightness, uBgContrast, uBgShadows, uBgHighlights, uBgSaturation, uBgWarmth);
                    }

                    color = clamp(mix(bgB, subjS, maskVal), 0.0, 1.0);
                }
            }

            // 5. Vignette fade to color
            if (uVigEnabled > 0.5 && uVigStrength > 0.0) {
                float vigMix = clamp(uVigStrength * d * (1.0 - uProtectVig * uVigProtection * maskVal), 0.0, 1.0);
                color = mix(color, uVigColor, vigMix);
            }

            // Optional subject/background mask visualization overlay
            if (abs(uShowMaskOverlay) > 0.001 && uHasMask > 0.5) {
                float overlayArea = (uShowMaskOverlay < 0.0) ? (1.0 - maskVal) : maskVal;
                float overlayStrength = clamp(abs(uShowMaskOverlay), 0.0, 1.0) * 0.5 * overlayArea;
                color = mix(color, float3(1.0, 0.15, 0.15), overlayStrength);
            }

            // 6. Triangular dither (+- 1/255), zeroed on exact black and white
            if (uDitherEnabled > 0.5) {
                float n1 = hash01(fragCoord);
                float n2 = hash01(fragCoord + float2(17.0, 31.0));
                float dither = (n1 + n2 - 1.0) / 255.0;
                float3 edgeGuard = step(float3(1.0 / 255.0), color) * step(color, float3(254.0 / 255.0));
                color = clamp(color + float3(dither) * edgeGuard, 0.0, 1.0);
            }

            return float4(float3(color), 1.0);
        }
    """

    private const val TAG = "WallpaperRenderer"

    /**
     * Reusable 2x2 black placeholder bitmap so BitmapShader uniforms are always bound safely.
     */
    fun createPlaceholderBitmap(): Bitmap =
        Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB)).apply {
            eraseColor(android.graphics.Color.BLACK)
        }

    fun createRuntimeShader(): RuntimeShader {
        return try {
            RuntimeShader(AGSL_SHADER)
        } catch (t: Throwable) {
            Log.e(TAG, "AGSL RuntimeShader compilation failed: ${t.message}", t)
            throw t
        }
    }

    fun createRuntimeShaderOrError(): Pair<RuntimeShader?, String?> {
        return try {
            RuntimeShader(AGSL_SHADER) to null
        } catch (t: Throwable) {
            val msg = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
            Log.e(TAG, "AGSL RuntimeShader compilation failed: $msg", t)
            null to msg
        }
    }

    fun createBitmapShader(bitmap: Bitmap): BitmapShader =
        BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            filterMode = BitmapShader.FILTER_MODE_LINEAR
        }

    fun bindTextures(
        shader: RuntimeShader,
        sourceBitmap: Bitmap,
        sourceShader: BitmapShader,
        blurredBitmap: Bitmap?,
        blurredShader: BitmapShader?,
        maskBitmap: Bitmap?,
        maskShader: BitmapShader?,
        placeholderShader: BitmapShader,
        bgColorBitmap: Bitmap? = null,
        bgColorShader: BitmapShader? = null
    ) {
        shader.setInputShader("uSource", sourceShader)
        shader.setFloatUniform("uSourceSize", sourceBitmap.width.toFloat(), sourceBitmap.height.toFloat())

        if (blurredBitmap != null && blurredShader != null) {
            shader.setInputShader("uBlurred", blurredShader)
            shader.setFloatUniform("uBlurredSize", blurredBitmap.width.toFloat(), blurredBitmap.height.toFloat())
            shader.setFloatUniform("uHasBlurTexture", 1f)
        } else {
            shader.setInputShader("uBlurred", sourceShader)
            shader.setFloatUniform("uBlurredSize", sourceBitmap.width.toFloat(), sourceBitmap.height.toFloat())
            shader.setFloatUniform("uHasBlurTexture", 0f)
        }

        if (maskBitmap != null && maskShader != null) {
            shader.setInputShader("uMask", maskShader)
            shader.setFloatUniform("uMaskSize", maskBitmap.width.toFloat(), maskBitmap.height.toFloat())
            shader.setFloatUniform("uHasMask", 1f)
        } else {
            shader.setInputShader("uMask", placeholderShader)
            shader.setFloatUniform("uMaskSize", 2f, 2f)
            shader.setFloatUniform("uHasMask", 0f)
        }

        if (bgColorBitmap != null && bgColorShader != null) {
            shader.setInputShader("uBgColor", bgColorShader)
            shader.setFloatUniform("uBgColorSize", bgColorBitmap.width.toFloat(), bgColorBitmap.height.toFloat())
            shader.setFloatUniform("uHasBgTexture", 1f)
        } else {
            shader.setInputShader("uBgColor", sourceShader)
            shader.setFloatUniform("uBgColorSize", sourceBitmap.width.toFloat(), sourceBitmap.height.toFloat())
            shader.setFloatUniform("uHasBgTexture", 0f)
        }
    }

    fun updateUniforms(
        shader: RuntimeShader,
        resolutionW: Float,
        resolutionH: Float,
        sourceMatrix: Mat3,
        maskMatrix: Mat3,
        params: EditParams,
        compareOriginal: Boolean = false,
        showMaskOverlay: Boolean = false,
        ditherEnabled: Boolean = true,
        maskOverlayAlpha: Float = if (showMaskOverlay) 1f else 0f,
        maskOverlayBackground: Boolean = false
    ) {
        updateUniforms(
            shader = shader,
            resolutionW = resolutionW,
            resolutionH = resolutionH,
            sourceMatrixArray = sourceMatrix.toColumnMajorArray(),
            maskMatrixArray = maskMatrix.toColumnMajorArray(),
            params = params,
            compareOriginal = compareOriginal,
            showMaskOverlay = showMaskOverlay,
            ditherEnabled = ditherEnabled,
            maskOverlayAlpha = maskOverlayAlpha,
            maskOverlayBackground = maskOverlayBackground
        )
    }

    fun updateUniforms(
        shader: RuntimeShader,
        resolutionW: Float,
        resolutionH: Float,
        sourceMatrixArray: FloatArray,
        maskMatrixArray: FloatArray,
        params: EditParams,
        compareOriginal: Boolean = false,
        showMaskOverlay: Boolean = false,
        ditherEnabled: Boolean = true,
        maskOverlayAlpha: Float = if (showMaskOverlay) 1f else 0f,
        maskOverlayBackground: Boolean = false
    ) {
        shader.setFloatUniform("uResolution", resolutionW.coerceAtLeast(1f), resolutionH.coerceAtLeast(1f))
        shader.setFloatUniform("uSourceMatrix", sourceMatrixArray)
        shader.setFloatUniform("uMaskMatrix", maskMatrixArray)

        shader.setFloatUniform("uCompareOriginal", if (compareOriginal) 1f else 0f)
        val clampedMaskAlpha = maskOverlayAlpha.coerceIn(0f, 1f)
        val signedOverlay = if (maskOverlayBackground) -clampedMaskAlpha else clampedMaskAlpha
        shader.setFloatUniform("uShowMaskOverlay", signedOverlay)
        shader.setFloatUniform("uDitherEnabled", if (ditherEnabled) 1f else 0f)

        val vig = params.look.vignette
        shader.setFloatUniform("uVigEnabled", if (vig.enabled) 1f else 0f)
        shader.setFloatUniform("uVigCircle", if (vig.shape.name == "CIRCLE") 1f else 0f)
        shader.setFloatUniform("uVigStrength", SliderMath.unipolar(vig.strength))
        shader.setFloatUniform("uVigMid", SliderMath.vignetteMidpoint(vig.size))
        shader.setFloatUniform("uVigFeather", SliderMath.vignetteFeather(vig.feather))
        shader.setFloatUniform("uVigRoundnessN", SliderMath.vignetteRoundnessExponent(vig.roundness))
        shader.setFloatUniform("uVigStretchFactor", SliderMath.vignetteStretchFactor(vig.stretch))
        shader.setFloatUniform("uVigCenter", vig.centerX, vig.centerY)

        val vr = ((vig.colorArgb ushr 16) and 0xFF) / 255f
        val vg = ((vig.colorArgb ushr 8) and 0xFF) / 255f
        val vb = (vig.colorArgb and 0xFF) / 255f
        shader.setFloatUniform("uVigColor", vr, vg, vb)

        val blur = params.look.blur
        shader.setFloatUniform("uBlurAmount", if (blur.enabled) SliderMath.unipolar(blur.amount) else 0f)
        shader.setFloatUniform("uBlurLinked", if (blur.linked) 1f else 0f)
        shader.setFloatUniform("uBlurMid", SliderMath.vignetteMidpoint(blur.size))
        shader.setFloatUniform("uBlurFeather", SliderMath.vignetteFeather(blur.feather))

        val adj = params.look.adjust
        val imgAdj = adj.image
        shader.setFloatUniform("uBrightness", SliderMath.bipolar(imgAdj.brightness))
        shader.setFloatUniform("uContrast", SliderMath.bipolar(imgAdj.contrast))
        shader.setFloatUniform("uShadows", SliderMath.bipolar(imgAdj.shadows))
        shader.setFloatUniform("uHighlights", SliderMath.bipolar(imgAdj.highlights))
        shader.setFloatUniform("uSaturation", SliderMath.bipolar(imgAdj.saturation))
        shader.setFloatUniform("uWarmth", SliderMath.bipolar(imgAdj.warmth))

        val subj = params.look.subject
        shader.setFloatUniform("uProtectVig", if (subj.protectVignette) 1f else 0f)
        shader.setFloatUniform("uProtectBlur", if (subj.protectBlur) 1f else 0f)
        shader.setFloatUniform("uVigProtection", SliderMath.unipolar(subj.vignetteProtection))
        shader.setFloatUniform("uBlurProtection", SliderMath.unipolar(subj.blurProtection))

        val subjAdj = adj.subject
        shader.setFloatUniform("uSubjBrightness", SliderMath.bipolar(subjAdj.brightness))
        shader.setFloatUniform("uSubjContrast", SliderMath.bipolar(subjAdj.contrast))
        shader.setFloatUniform("uSubjShadows", SliderMath.bipolar(subjAdj.shadows))
        shader.setFloatUniform("uSubjHighlights", SliderMath.bipolar(subjAdj.highlights))
        shader.setFloatUniform("uSubjSaturation", SliderMath.bipolar(subjAdj.saturation))
        shader.setFloatUniform("uSubjWarmth", SliderMath.bipolar(subjAdj.warmth))

        val bgAdj = adj.background
        shader.setFloatUniform("uBgBrightness", SliderMath.bipolar(bgAdj.brightness))
        shader.setFloatUniform("uBgContrast", SliderMath.bipolar(bgAdj.contrast))
        shader.setFloatUniform("uBgShadows", SliderMath.bipolar(bgAdj.shadows))
        shader.setFloatUniform("uBgHighlights", SliderMath.bipolar(bgAdj.highlights))
        shader.setFloatUniform("uBgSaturation", SliderMath.bipolar(bgAdj.saturation))
        shader.setFloatUniform("uBgWarmth", SliderMath.bipolar(bgAdj.warmth))

        val fill = subj.bgFillColorArgb
        if (fill != null) {
            shader.setFloatUniform("uHasBgFill", 1f)
            shader.setFloatUniform(
                "uBgFillColor",
                ((fill ushr 16) and 0xFF) / 255f,
                ((fill ushr 8) and 0xFF) / 255f,
                (fill and 0xFF) / 255f
            )
        } else {
            shader.setFloatUniform("uHasBgFill", 0f)
            shader.setFloatUniform("uBgFillColor", 0f, 0f, 0f)
        }
        shader.setFloatUniform("uEdgeCleanup", SliderMath.unipolar(subj.edgeCleanup))
    }

    /**
     * Helper to build source/mask matrices for preview (where sourceBitmap == full preview texture).
     */
    fun previewMatrices(
        sourceW: Int,
        sourceH: Int,
        outW: Int,
        outH: Int,
        params: EditParams
    ): Pair<Mat3, Mat3> {
        val m = GeometryMath.frameToSourceMatrix(sourceW, sourceH, outW, outH, params.geometry)
        return m to m
    }
}
