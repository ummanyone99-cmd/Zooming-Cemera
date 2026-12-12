package com.smoothzoom.app

import android.graphics.ColorMatrix
import androidx.media3.common.Effect
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.RgbAdjustment

/**
 * A look that can be shown live (cheap [previewMatrix]) and baked into the
 * exported video (Media3 [buildEffects] + optional sharpening).
 */
class VideoFilter(
    val name: String,
    val previewMatrix: ColorMatrix?,
    /** 0 = off. Strength of the sharpening pass applied at export. */
    val sharpen: Float = 0f,
    /** If true, picking this filter pre-selects the 4K export size. */
    val forces4k: Boolean = false,
    private val effectsFactory: () -> List<Effect> = { emptyList() }
) {
    fun buildEffects(): List<Effect> = effectsFactory()
}

object Filters {

    private fun cm(
        saturation: Float = 1f,
        contrast: Float = 1f,
        r: Float = 1f,
        g: Float = 1f,
        b: Float = 1f
    ): ColorMatrix {
        val m = ColorMatrix()
        m.setSaturation(saturation)
        val t = 127.5f * (1f - contrast)
        val c = ColorMatrix(
            floatArrayOf(
                contrast * r, 0f, 0f, 0f, t,
                0f, contrast * g, 0f, 0f, t,
                0f, 0f, contrast * b, 0f, t,
                0f, 0f, 0f, 1f, 0f
            )
        )
        m.postConcat(c)
        return m
    }

    private fun rgb(r: Float, g: Float, b: Float): Effect =
        RgbAdjustment.Builder().setRedScale(r).setGreenScale(g).setBlueScale(b).build()

    private fun sat(amount: Float): Effect =
        HslAdjustment.Builder().adjustSaturation(amount).build()

    val all: List<VideoFilter> = listOf(
        VideoFilter("Original", null),
        VideoFilter(
            name = "4K Ultra",
            previewMatrix = cm(saturation = 1.12f, contrast = 1.12f),
            sharpen = 0.7f,
            forces4k = true
        ) { listOf(Contrast(0.12f), sat(12f)) },
        VideoFilter("Cinematic", cm(saturation = 0.9f, contrast = 1.15f, r = 1.05f, b = 0.95f)) {
            listOf(Contrast(0.15f), sat(-10f), rgb(1.05f, 1.0f, 0.95f))
        },
        VideoFilter("Vivid", cm(saturation = 1.4f, contrast = 1.1f)) {
            listOf(Contrast(0.1f), sat(40f))
        },
        VideoFilter("Warm", cm(r = 1.08f, b = 0.92f)) {
            listOf(rgb(1.08f, 1.0f, 0.92f))
        },
        VideoFilter("Cool", cm(r = 0.92f, b = 1.08f)) {
            listOf(rgb(0.92f, 1.0f, 1.08f))
        },
        VideoFilter("B&W", cm(saturation = 0f, contrast = 1.15f)) {
            listOf(sat(-100f), Contrast(0.15f))
        },
        VideoFilter("Vintage", cm(saturation = 0.7f, contrast = 0.95f, r = 1.08f, b = 0.85f)) {
            listOf(sat(-30f), rgb(1.08f, 1.0f, 0.85f), Contrast(-0.05f))
        }
    )
}
