package com.muhammed.downloadipy

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.View

/**
 * The backdrop the glass sits on: a near-black vertical gradient with two soft
 * colour glows. On Android 12+ the whole layer is blurred by the system, which
 * is what gives the panels their frosted edge. It is not Apple's liquid glass -
 * Android has no equivalent - it is blur, translucency and layering.
 */
class GlassBackdrop @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val greenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bluePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setRenderEffect(
                android.graphics.RenderEffect.createBlurEffect(110f, 110f, Shader.TileMode.CLAMP)
            )
        }
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        if (width == 0 || height == 0) return

        basePaint.shader = LinearGradient(
            0f, 0f, 0f, height.toFloat(),
            intArrayOf(0xFF0C0E14.toInt(), 0xFF080A0F.toInt(), 0xFF040508.toInt()),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )

        bluePaint.shader = RadialGradient(
            width * 0.82f, height * 0.06f, width * 0.95f,
            intArrayOf(0x662F5BD8, 0x00000000),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )

        greenPaint.shader = RadialGradient(
            width * 0.08f, height * 0.92f, width * 0.85f,
            intArrayOf(0x3D1ED760, 0x00000000),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), basePaint)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bluePaint)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), greenPaint)
    }
}
