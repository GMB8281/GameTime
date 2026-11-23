package com.marinov.gametime.ui.common

import android.content.Context
import android.content.res.Configuration
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Medidas reais de uma célula da grade. Tudo em pixels, derivado da largura disponível.
 * O card é quadrado, logo a caixa interna de conteúdo também é (contentSizePx × contentSizePx).
 */
data class GridMetrics(
    val spanCount: Int,
    val showLabels: Boolean,
    val contentPaddingPx: Int,
    val contentSizePx: Int,
    val iconSizePx: Int,
    val gapPx: Int,
    val labelHeightPx: Int,
    val labelMaxTextPx: Float,
    val labelMinTextPx: Float
)

/**
 * Cálculo da grade à prova de clipping:
 *  - o número de colunas respeita um tamanho MÍNIMO de célula (ícone + 2 linhas + moldura);
 *  - o ícone recebe tamanho exato, limitado pela caixa interna;
 *  - o rótulo recebe altura exata para 2 linhas e corpo escolhido por medição real do texto.
 */
object GridSizing {

    // Padding horizontal do RecyclerView (fragment_grid.xml / activity_picker.xml)
    private const val GRID_PADDING_DP = 14f

    // NavigationRailView (layout-land e layout-sw600dp)
    private const val RAIL_WIDTH_DP = 80f

    private const val CELL_MARGIN_DP = 6f      // layout_margin do card (cada lado)
    private const val CARD_STROKE_DP = 2f      // app:strokeWidth (cada lado)
    private const val CONTENT_PADDING_DP = 8f  // padding interno (cada lado)

    private const val ICON_MAX_DP = 48f        // mesmo tamanho do IconRasterizer
    private const val ICON_MIN_DP = 30f
    private const val GAP_DP = 6f

    private const val LABEL_MAX_SP = 14f       // textAppearanceLabelLarge
    private const val LABEL_MIN_SP = 8f
    private const val LABEL_LINES = 2
    private const val LINE_FACTOR = 1.45f      // altura da linha / corpo (folga sobre 20/14)
    private const val SIZE_STEPS = 12          // 14sp → 8sp em passos de 0,5sp

    private const val PREFERRED_CELL_LABELS_DP = 128f
    private const val PREFERRED_CELL_ICONS_DP = 92f
    private const val MIN_COLUMNS = 3
    private const val MAX_COLUMNS_LABELS = 8
    private const val MAX_COLUMNS_ICONS = 12

    /** Estimativa usada só no primeiro frame (antes de o RecyclerView ser medido). */
    fun estimateAvailableWidthPx(context: Context): Int {
        val res = context.resources
        val config = res.configuration
        val density = res.displayMetrics.density
        val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
        val rail = if (landscape || config.smallestScreenWidthDp >= 600) RAIL_WIDTH_DP else 0f
        val usableDp = config.screenWidthDp - rail - 2 * GRID_PADDING_DP
        return (usableDp * density).toInt().coerceAtLeast((64 * density).toInt())
    }

    fun compute(context: Context, availableWidthPx: Int, showLabels: Boolean): GridMetrics {
        val dm = context.resources.displayMetrics
        val density = dm.density

        fun dp(value: Float) = value * density
        fun sp(value: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, dm)

        val width = availableWidthPx.toFloat().coerceAtLeast(dp(64f))
        val margin = dp(CELL_MARGIN_DP)
        val stroke = dp(CARD_STROKE_DP)
        val padding = dp(CONTENT_PADDING_DP)
        val gap = if (showLabels) dp(GAP_DP) else 0f
        val overhead = 2 * margin + 2 * stroke + 2 * padding

        val iconMax = dp(ICON_MAX_DP)
        val iconMin = dp(ICON_MIN_DP)
        val maxText = sp(LABEL_MAX_SP)
        val minText = sp(LABEL_MIN_SP)
        val maxLine = maxText * LINE_FACTOR
        val minLine = minText * LINE_FACTOR
        val labelBlockMax = if (showLabels) LABEL_LINES * maxLine else 0f
        val labelBlockMin = if (showLabels) LABEL_LINES * minLine else 0f

        // Menor célula que ainda comporta ícone + 2 linhas sem cortar nada.
        val minCell = overhead + iconMin + gap + labelBlockMin
        val preferredCell = max(
            if (showLabels) dp(PREFERRED_CELL_LABELS_DP) else dp(PREFERRED_CELL_ICONS_DP),
            minCell
        )
        val maxColumns = if (showLabels) MAX_COLUMNS_LABELS else MAX_COLUMNS_ICONS

        val fitColumns = floor(width / minCell).toInt().coerceAtLeast(1)
        val desiredColumns = floor(width / preferredCell).toInt().coerceAtLeast(MIN_COLUMNS)
        val span = desiredColumns.coerceAtMost(fitColumns).coerceAtMost(maxColumns)

        val cell = width / span
        val content = (cell - overhead).coerceAtLeast(dp(24f))

        val iconSize: Float
        val labelHeight: Float
        if (showLabels) {
            val ideal = content - gap - labelBlockMax
            iconSize = ideal.coerceIn(min(iconMin, content), iconMax)
            labelHeight = min(content - iconSize - gap, labelBlockMax).coerceAtLeast(0f)
        } else {
            iconSize = min(iconMax, content)
            labelHeight = 0f
        }

        return GridMetrics(
            spanCount = span,
            showLabels = showLabels,
            contentPaddingPx = padding.toInt(),
            contentSizePx = content.toInt().coerceAtLeast(1),
            iconSizePx = iconSize.toInt().coerceAtLeast(1),
            gapPx = gap.toInt(),
            labelHeightPx = labelHeight.toInt(),
            labelMaxTextPx = maxText,
            labelMinTextPx = minText
        )
    }

    /**
     * Maior corpo (entre labelMaxTextPx e labelMinTextPx) em que TODOS os títulos cabem
     * em até 2 linhas, sem elipse e sem estourar a altura do rótulo.
     * Testa os títulos mais largos — custo único por mudança de dados/métricas.
     */
    fun fitLabelTextSize(
        paint: TextPaint,
        titles: List<String>,
        metrics: GridMetrics,
        lineSpacingExtra: Float,
        lineSpacingMultiplier: Float,
        includeFontPadding: Boolean
    ): Float {
        if (!metrics.showLabels) return metrics.labelMaxTextPx
        val width = metrics.contentSizePx
        val height = metrics.labelHeightPx
        if (titles.isEmpty() || width <= 0 || height <= 0) return metrics.labelMinTextPx

        val probe = TextPaint(paint)
        probe.textSize = metrics.labelMaxTextPx
        val candidates = titles.sortedByDescending { probe.measureText(it) }.take(4)

        val step = (metrics.labelMaxTextPx - metrics.labelMinTextPx) / SIZE_STEPS
        var size = metrics.labelMaxTextPx
        while (size >= metrics.labelMinTextPx - 0.01f) {
            probe.textSize = size
            if (candidates.all { fits(it, probe, width, height, lineSpacingExtra, lineSpacingMultiplier, includeFontPadding) }) {
                return size
            }
            size -= step
        }
        return metrics.labelMinTextPx
    }

    private fun fits(
        text: String,
        paint: TextPaint,
        width: Int,
        height: Int,
        lineSpacingExtra: Float,
        lineSpacingMultiplier: Float,
        includeFontPadding: Boolean
    ): Boolean {
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setMaxLines(LABEL_LINES)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(includeFontPadding)
            .setLineSpacing(lineSpacingExtra, lineSpacingMultiplier)
            .build()
        if (layout.height > height || layout.lineCount > LABEL_LINES) return false
        for (line in 0 until layout.lineCount) {
            if (layout.getEllipsisCount(line) > 0) return false
        }
        return true
    }
}