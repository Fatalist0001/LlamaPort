package com.llamaport.app.ui.components

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.util.Log
import androidx.annotation.RequiresApi
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Builds the contours from a changing height field, rather than moving a bitmap. */
@RequiresApi(33)
internal class TopographyShader private constructor(private val shader: RuntimeShader) {
    private val paint = Paint().apply { this.shader = this@TopographyShader.shader }

    fun draw(
        canvas: Canvas,
        width: Float,
        height: Float,
        density: Float,
        phase: Float,
        background: Int,
        contour: Int,
    ) {
        val angle = phase * 2.0 * PI
        shader.setFloatUniform("coordinate_scale", 4.6f / minOf(width, height).coerceAtLeast(1f))
        shader.setFloatUniform("phase", angle.toFloat())
        shader.setFloatUniform(
            "deformation",
            sin(angle).toFloat(), (cos(angle) - 1.0).toFloat(),
            sin(2.0 * angle).toFloat(), (cos(2.0 * angle) - 1.0).toFloat(),
        )
        shader.setFloatUniform("line_half_width", 0.4f * density)
        shader.setColorUniform("background", background)
        shader.setColorUniform("contour", contour)
        canvas.drawRect(0f, 0f, width, height, paint)
    }

    companion object {
        fun createOrNull(): TopographyShader? = try {
            TopographyShader(RuntimeShader(SOURCE))
        } catch (error: IllegalArgumentException) {
            Log.e("TopographyShader", "AGSL compilation failed; using the static contours", error)
            null
        }

        private const val SOURCE = """
uniform float coordinate_scale;
uniform float phase;
uniform float4 deformation;
uniform float line_half_width;
layout(color) uniform half4 background;
layout(color) uniform half4 contour;

// Height and its analytic spatial gradient: no derivative extension or extra samples.
float3 terrainWave(float2 p, float2 a, float2 b, float2 offset) {
    float u = dot(p, a) + offset.x;
    float v = dot(p, b) + offset.y;
    float su = sin(u);
    float sv = sin(v);
    float2 gradient = cos(u) * sv * a + su * cos(v) * b;
    return float3(su * sv, gradient);
}

half4 main(float2 pixel) {
    // Screen coordinates stay anchored. The warp changes locally, not as a pan.
    float2 p = pixel * coordinate_scale + float2(0.8, -0.6);
    float2 bend = float2(0.86 * p.y + phase, 0.73 * p.x - phase);
    float2 q = p + float2(0.68 * sin(bend.x), 0.62 * cos(bend.y));

    // Different directions, scales and phase responses make neighboring contours
    // change curvature and spacing independently. Every term has the same cycle.
    float3 terrain =
        0.27 * terrainWave(q, float2(0.95, 0.35), float2(-0.21, 0.87),
                          float2(0.32 * deformation.x, -0.27 * deformation.y)) +
        0.14 * terrainWave(q, float2(-1.25, 0.83), float2(0.70, 1.23),
                          float2(-0.45 * deformation.y, 0.38 * deformation.x)) +
        0.065 * terrainWave(q, float2(1.97, 1.39), float2(-1.35, 2.07),
                           float2(0.45 * deformation.z, 0.40 * deformation.w));

    // Chain rule through the warp keeps line width stable as the field deforms.
    float2 gradient = float2(
        terrain.y - 0.4526 * sin(bend.y) * terrain.z,
        terrain.z + 0.5848 * cos(bend.x) * terrain.y
    );
    float level = (0.5 + terrain.x) * 28.0;
    float nearest = floor(level + 0.5);
    float slope = max(length(gradient) * 28.0 * coordinate_scale, 0.00001);
    float distance_px = abs(level - nearest) / slope;
    float coverage = 1.0 - smoothstep(line_half_width - 0.6, line_half_width + 0.6, distance_px);
    float index_line = 1.0 - step(0.5, mod(nearest, 5.0));
    float strength = mix(0.22, 0.38, index_line);
    return mix(background, contour, half(coverage * strength));
}
"""
    }
}
