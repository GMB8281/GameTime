package com.marinov.gametime.logic.apps

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable

/**
 * Converte ícones (AdaptiveIconDrawable, vetores etc.) em um bitmap já no tamanho exibido na grade.
 * Adaptive icons recalculam máscara e camadas a cada desenho/bind, o que causa engasgos no scroll;
 * um BitmapDrawable é só um blit. Rodar fora da main thread.
 */
object IconRasterizer {

    /** Mesmo tamanho do @id/grid_icon em item_grid_app.xml (48dp). */
    private const val ICON_SIZE_DP = 48

    fun rasterize(context: Context, drawable: Drawable?): Drawable? {
        if (drawable == null) return null
        return try {
            val size = (ICON_SIZE_DP * context.resources.displayMetrics.density)
                .toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(Canvas(bitmap))
            BitmapDrawable(context.resources, bitmap)
        } catch (_: Exception) {
            drawable
        }
    }
}