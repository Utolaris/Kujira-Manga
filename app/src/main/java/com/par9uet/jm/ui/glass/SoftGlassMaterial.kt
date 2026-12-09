package com.par9uet.jm.ui.glass

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import com.par9uet.jm.data.models.GlassEffect

/** Adapted material recipe: blur size, modest color lift, fixed translucency and a fine light grain.
 * Design reference: Hyper-PiliPlus GlassMaterialModifier / GlassRefractionShader / AdvancedMaterialTuning (GPL-3.0).
 * This implementation uses our shared RenderNode source rather than a second capture library.
 */
internal data class SoftGlassProfile(
    val saturation: Float,
    val contrast: Float,
    val brightness: Float,
    val tintAlpha: Float,
    val grain: Float,
)

private val saturationAnchors = listOf(16f to 1.05f, 34f to 1.02f, 52f to 1f, 72f to 0.98f, 92f to 0.95f)

internal fun softGlassProfile(level: Int, dark: Boolean): SoftGlassProfile {
    val radius = level.coerceIn(16, 168)
    val anchors = saturationAnchors
    val upper = anchors.indexOfFirst { radius <= it.first }
    val saturation = when {
        upper < 0 -> anchors.last().second
        upper == 0 -> anchors.first().second
        else -> {
            val (lowRadius, lowValue) = anchors[upper - 1]
            val (highRadius, highValue) = anchors[upper]
            lowValue + (highValue - lowValue) * (radius - lowRadius) / (highRadius - lowRadius)
        }
    }
    return SoftGlassProfile(saturation * 1.096648f, if (dark) 0.96f else 0.98f,
        if (dark) 0.025f else 0.015f, if (dark) 0.64f else 0.60f, 0.025f)
}

/** Shared by native glass surfaces and cover-image backgrounds. Foreground text is never filtered. */
@RequiresApi(31)
internal fun createGlassRenderEffect(
    material: GlassMaterialStyle,
    dark: Boolean,
    density: Float,
    width: Float,
    height: Float,
    padding: Float = 0f,
    cornerRadius: Float = 0f,
): RenderEffect? {
    val radius = material.blurRadius.value * density
    if (material.effect == GlassEffect.Gaussian) {
        return if (radius > 0f) RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP) else null
    }
    val profile = softGlassProfile(material.softLevel, dark)
    val colors = ColorMatrix().apply { setSaturation(profile.saturation) }
    val c = profile.contrast
    val lift = (0.5f * (1f - c) + profile.brightness) * 255f
    colors.postConcat(ColorMatrix(floatArrayOf(
        c, 0f, 0f, 0f, lift, 0f, c, 0f, 0f, lift,
        0f, 0f, c, 0f, lift, 0f, 0f, 0f, 1f, 0f,
    )))
    val colorEffect = RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(colors))
    val blurred = if (radius > 0f) RenderEffect.createBlurEffect(radius, radius, colorEffect, Shader.TileMode.CLAMP) else colorEffect
    return if (Build.VERSION.SDK_INT >= 33 && width > padding * 2 && height > padding * 2) {
        RenderEffect.createChainEffect(
            SoftGlassOptics.create(
                width = width,
                height = height,
                padding = padding,
                corner = cornerRadius,
                density = density,
                grain = profile.grain,
                dark = dark,
            ),
            blurred,
        )
    } else blurred
}

/**
 * AGSL 圆形透镜边缘折射 + 左上角方向性高光 + 极轻 RGB 色散 + 稳定表面噪点。
 * 参考 Hyper-PiliPlus / Deadliner `GlassRefractionShader.kt`（基于圆角矩形 SDF 与圆形透镜曲线）。
 * 全程约束采样坐标在 padded source 区域内，且噪点绑定到物理像素网格防止滚动闪烁。
 */
@RequiresApi(33)
private object SoftGlassOptics {
    private const val REFRACTION_HEIGHT_DP = 12f
    private const val REFRACTION_AMOUNT_DP = 4.2f
    private const val DEPTH_EFFECT = 0.22f
    private const val CHROMATIC_ABERRATION_DP = 0.55f
    private const val HIGHLIGHT_WIDTH_DP = 1.6f
    private const val HIGHLIGHT_ALPHA_LIGHT = 0.34f
    private const val HIGHLIGHT_ALPHA_DARK = 0.14f
    private const val HIGHLIGHT_GRAY = 0.96f

    private const val SHADER_SOURCE = """
        uniform shader content;
        uniform float2 content_origin;
        uniform float2 content_size;
        uniform float corner_radius;
        uniform float pixel_scale;
        uniform float refraction_height;
        uniform float refraction_amount;
        uniform float depth_effect;
        uniform float chromatic_aberration;
        uniform float noise_coefficient;
        uniform float highlight_width;
        uniform float highlight_alpha;
        uniform float highlight_gray;

        float roundedRectSdf(float2 coord, float2 halfSize, float radius) {
            float2 corner = abs(coord) - (halfSize - float2(radius));
            float outside = length(max(corner, float2(0.0))) - radius;
            float inside = min(max(corner.x, corner.y), 0.0);
            return outside + inside;
        }

        float2 roundedRectGradient(float2 coord, float2 halfSize, float radius) {
            float2 corner = abs(coord) - (halfSize - float2(radius));
            if (corner.x >= 0.0 || corner.y >= 0.0) {
                return sign(coord) * normalize(max(corner, float2(0.0)) + float2(0.0001));
            }
            float horizontal = step(corner.y, corner.x);
            return sign(coord) * float2(horizontal, 1.0 - horizontal);
        }

        float circularLens(float x) {
            x = clamp(x, 0.0, 1.0);
            return 1.0 - sqrt(max(1.0 - x * x, 0.0));
        }

        float stableNoise(float2 p, float scale) {
            return fract(sin(dot(floor(p / max(scale, 1.0)), float2(12.9898, 78.233))) * 43758.5453) - 0.5;
        }

        half4 main(float2 position) {
            float2 halfSize = max(content_size * 0.5, float2(1.0));
            float2 center = content_origin + halfSize;
            float2 centered = position - center;
            float radius = clamp(corner_radius, 0.0, min(halfSize.x, halfSize.y));
            float signedDistance = roundedRectSdf(centered, halfSize, radius);
            float innerDepth = max(-signedDistance, 0.0);
            float lensProgress = 1.0 - innerDepth / max(refraction_height, 0.001);
            float lens = circularLens(lensProgress);

            float gradientRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
            float2 normal = roundedRectGradient(centered, halfSize, gradientRadius);
            float2 radial = centered / max(length(centered), 0.001);
            normal = normalize(normal + radial * depth_effect + float2(0.0001));

            float2 sampleMin = content_origin + float2(0.5);
            float2 sampleMax = content_origin + content_size - float2(0.5);
            float2 refractedPosition = clamp(
                position - normal * refraction_amount * lens,
                sampleMin,
                sampleMax
            );
            half4 color = content.eval(refractedPosition);
            if (chromatic_aberration > 0.001) {
                float2 dispersion = normal * chromatic_aberration * lens;
                half4 redSample = content.eval(clamp(refractedPosition - dispersion, sampleMin, sampleMax));
                half4 blueSample = content.eval(clamp(refractedPosition + dispersion, sampleMin, sampleMax));
                color.r = redSample.r;
                color.b = blueSample.b;
            }

            if (highlight_alpha > 0.001) {
                float edgeWidth = max(0.5, highlight_width);
                float rim = 1.0 - smoothstep(0.0, edgeWidth, innerDepth);
                float2 lightDirection = normalize(float2(-0.58, -0.82));
                float directional = pow(abs(dot(normal, lightDirection)), 4.0);
                float edgeLight = highlight_alpha * rim * (0.30 + directional * 0.70);
                color.rgb = mix(color.rgb, half3(highlight_gray * color.a), half(edgeLight));
            }

            if (noise_coefficient > 0.0) {
                float n = stableNoise(position, pixel_scale) * noise_coefficient * float(color.a);
                color.rgb = half3(clamp(float3(color.rgb) + n, 0.0, float(color.a)));
            }
            return color;
        }
    """

    fun create(
        width: Float,
        height: Float,
        padding: Float,
        corner: Float,
        density: Float,
        grain: Float,
        dark: Boolean,
    ): RenderEffect {
        val innerWidth = (width - padding * 2f).coerceAtLeast(1f)
        val innerHeight = (height - padding * 2f).coerceAtLeast(1f)
        // 无圆角的全屏封面背景不做边缘折射高光，只保留色彩/模糊/噪点。
        val isPanelSurface = corner > 0.5f
        val shader = android.graphics.RuntimeShader(SHADER_SOURCE)
        shader.setFloatUniform("content_origin", padding, padding)
        shader.setFloatUniform("content_size", innerWidth, innerHeight)
        shader.setFloatUniform("corner_radius", corner)
        shader.setFloatUniform("pixel_scale", density.coerceAtLeast(1f))
        shader.setFloatUniform("refraction_height", REFRACTION_HEIGHT_DP * density)
        shader.setFloatUniform(
            "refraction_amount",
            if (isPanelSurface) REFRACTION_AMOUNT_DP * density else 0f,
        )
        shader.setFloatUniform("depth_effect", DEPTH_EFFECT)
        shader.setFloatUniform(
            "chromatic_aberration",
            if (isPanelSurface) CHROMATIC_ABERRATION_DP * density else 0f,
        )
        shader.setFloatUniform("noise_coefficient", grain)
        shader.setFloatUniform("highlight_width", HIGHLIGHT_WIDTH_DP * density)
        shader.setFloatUniform(
            "highlight_alpha",
            if (!isPanelSurface) 0f else if (dark) HIGHLIGHT_ALPHA_DARK else HIGHLIGHT_ALPHA_LIGHT,
        )
        shader.setFloatUniform("highlight_gray", HIGHLIGHT_GRAY)
        return RenderEffect.createRuntimeShaderEffect(shader, "content")
    }
}

/** Cover layers may redraw during scroll; keep shader compilation tied to material/size changes. */
@RequiresApi(31)
internal class GlassImageEffectCache(
    private val material: GlassMaterialStyle,
    private val dark: Boolean,
    private val density: Float,
) {
    private var width = -1f
    private var height = -1f
    private var effect: RenderEffect? = null

    fun effectFor(width: Float, height: Float): RenderEffect? {
        if (this.width != width || this.height != height) {
            effect = createGlassRenderEffect(material, dark, density, width, height)
            this.width = width
            this.height = height
        }
        return effect
    }
}
