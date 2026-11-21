package com.marinov.gametime.ui.widget

import android.content.Context
import android.util.AttributeSet
import com.google.android.material.card.MaterialCardView

/** Card sempre quadrado (altura = largura da célula da grade). */
class SquareCardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.materialCardViewStyle
) : MaterialCardView(context, attrs, defStyleAttr) {

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, widthMeasureSpec)
    }
}