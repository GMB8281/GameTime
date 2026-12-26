package com.marinov.gametime.ui.overlay

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.marinov.gametime.R
import com.marinov.gametime.logic.apps.AppScanner
import com.marinov.gametime.logic.apps.GameApp
import com.marinov.gametime.logic.apps.GameRepository
import com.marinov.gametime.logic.overlay.ForegroundAppTracker
import com.marinov.gametime.logic.root.RootShell
import com.marinov.gametime.logic.settings.SettingsRepository
import com.marinov.gametime.logic.shortcuts.ShortcutEntry
import com.marinov.gametime.logic.shortcuts.ShortcutLaunchResult
import com.marinov.gametime.logic.shortcuts.ShortcutRepository
import com.marinov.gametime.ui.common.UiUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Overlay estilo XMB sobre o jogo atual: fundo preto transparente, linha horizontal
 * de ícones (voltar/fechar app atual + jogos + atalhos), item selecionado em destaque.
 *
 * O fundo cobre a tela INTEIRA, inclusive por baixo da barra de status (e do recorte),
 * via FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS + modo de cutout (API 28+).
 * O conteúdo fica recuado das barras via insets.
 *
 * Janela focável enquanto aberta: captura todo o gamepad; o jogo atrás não recebe nada.
 * Nunca abre com a tela desligada ou o dispositivo bloqueado.
 */
@SuppressLint("StaticFieldLeak")
object GameOverlayController {

    private sealed class Item {
        abstract val title: String
        abstract val icon: Drawable?

        data class Resume(override val title: String, override val icon: Drawable?) : Item()
        data class CloseApp(
            override val title: String,
            override val icon: Drawable?,
            val packageName: String
        ) : Item()

        data class Game(val app: GameApp) : Item() {
            override val title: String get() = app.label
            override val icon: Drawable? get() = app.icon
        }

        data class Shortcut(val entry: ShortcutEntry) : Item() {
            override val title: String get() = entry.label
            override val icon: Drawable? get() = entry.icon
        }
    }

    @Volatile
    var isShowing = false
        private set

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var appContext: Context? = null
    private var root: View? = null
    private var recycler: RecyclerView? = null
    private var selectedLabel: TextView? = null
    private var currentAppText: TextView? = null
    private var adapter: OverlayAdapter? = null
    private var targetApp: String? = null
    private var selected = 0
    private var dataJob: Job? = null

    fun show(context: Context) {
        main.post { showNow(context.applicationContext) }
    }

    fun dismiss() {
        main.post { dismissNow() }
    }

    // ---------------------------------------------------------------------------------------
    // Janela
    // ---------------------------------------------------------------------------------------

    @SuppressLint("InflateParams")
    private fun showNow(context: Context) {
        if (isShowing) return
        if (!Settings.canDrawOverlays(context)) {
            UiUtils.toast(context, context.getString(R.string.overlay_permission_failed))
            return
        }
        if (!isScreenInteractive(context) || isKeyguardLocked(context)) return

        GameRepository.init(context)
        ShortcutRepository.init(context)
        GameRepository.refresh()

        val themedContext = ContextThemeWrapper(context, R.style.Theme_GameTime)
        appContext = themedContext

        targetApp = ForegroundAppTracker.currentPackage?.takeIf { it != context.packageName }

        val view = LayoutInflater.from(themedContext)
            .inflate(R.layout.overlay_game_time, null) as ViewGroup
        root = view
        currentAppText = view.findViewById(R.id.overlay_current_app)
        selectedLabel = view.findViewById(R.id.overlay_selected_label)
        val rv = view.findViewById<RecyclerView>(R.id.overlay_row)
        recycler = rv
        rv.layoutManager = LinearLayoutManager(themedContext, LinearLayoutManager.HORIZONTAL, false)
        val pad = (context.resources.displayMetrics.widthPixels / 2 - dp(64))
            .coerceAtLeast(dp(24))
        rv.setPaddingRelative(pad, dp(12), pad, dp(12))
        rv.clipToPadding = false
        val a = OverlayAdapter()
        adapter = a
        rv.adapter = a

        view.setOnClickListener { dismissNow() }

        view.setOnKeyListener { _, _, event -> handleKey(event) }
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        view.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS

        rebuild()

        val wm = context.getSystemService(WindowManager::class.java)
        if (wm == null) {
            cleanup()
            return
        }
        val type = if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        // LAYOUT_IN_SCREEN + NO_LIMITS: a janela ocupa a tela toda e o fundo desenha
        // por baixo da barra de status / barra de navegação / recorte.
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "GameTimeOverlay"
            // layoutInDisplayCutoutMode: API 28+. ALWAYS: API 30+.
            if (Build.VERSION.SDK_INT >= 30) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        try {
            wm.addView(view, params)
        } catch (_: Exception) {
            cleanup()
            UiUtils.toast(context, context.getString(R.string.overlay_permission_failed))
            return
        }
        isShowing = true
        UiUtils.applySystemBarInsets(view, true)
        view.requestFocus()
        select(0, smooth = false)
        startDataCollector()
    }

    /** Mantém o overlay sincronizado com jogos/atalhos (ordem e adições/remoções) enquanto aberto. */
    private fun startDataCollector() {
        dataJob?.cancel()
        dataJob = scope.launch {
            combine(GameRepository.games, ShortcutRepository.saved) { games, shortcuts ->
                games to shortcuts
            }.collect {
                main.post { if (isShowing) rebuild() }
            }
        }
    }

    private fun dismissNow() {
        val view = root
        val wm = appContext?.getSystemService(WindowManager::class.java)
        if (view != null && wm != null) {
            try {
                wm.removeViewImmediate(view)
            } catch (_: Exception) {
            }
        }
        isShowing = false
        cleanup()
    }

    private fun cleanup() {
        dataJob?.cancel()
        dataJob = null
        recycler?.adapter = null
        root = null
        recycler = null
        adapter = null
        selectedLabel = null
        currentAppText = null
        targetApp = null
        selected = 0
        appContext = null
    }

    private fun isScreenInteractive(context: Context): Boolean = try {
        context.getSystemService(PowerManager::class.java)?.isInteractive ?: true
    } catch (_: Exception) {
        true
    }

    private fun isKeyguardLocked(context: Context): Boolean = try {
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked ?: false
    } catch (_: Exception) {
        false
    }

    // ---------------------------------------------------------------------------------------
    // Conteúdo
    // ---------------------------------------------------------------------------------------

    private fun rebuild() {
        val context = appContext ?: return
        val items = mutableListOf<Item>()
        val target = targetApp
        if (target != null) {
            items += Item.Resume(
                context.getString(R.string.overlay_resume),
                ContextCompat.getDrawable(context, R.drawable.ic_play)
            )
            items += Item.CloseApp(
                context.getString(R.string.overlay_close_app),
                ContextCompat.getDrawable(context, R.drawable.ic_delete),
                target
            )
        } else {
            items += Item.Resume(
                context.getString(R.string.overlay_close),
                ContextCompat.getDrawable(context, R.drawable.ic_arrow_back)
            )
        }
        // Jogos na MESMA ordem da tela Início, depois os atalhos na ordem da tela Atalhos.
        GameRepository.games.value.forEach { items += Item.Game(it) }
        ShortcutRepository.saved.value.forEach { items += Item.Shortcut(it) }
        adapter?.submit(items)

        currentAppText?.text = if (target != null) {
            val label = AppScanner.appLabel(context, target) ?: target
            context.getString(R.string.overlay_current_app_format, label)
        } else {
            context.getString(R.string.overlay_no_app)
        }
        selected = selected.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        select(selected, smooth = false)
    }

    private fun select(position: Int, smooth: Boolean) {
        val a = adapter ?: return
        if (a.itemCount == 0) return
        val old = selected
        selected = position.coerceIn(0, a.itemCount - 1)
        if (old != selected) a.notifyItemChanged(old)
        a.notifyItemChanged(selected)
        selectedLabel?.text = a.titleAt(selected)
        val rv = recycler ?: return
        if (smooth) {
            val scroller = object : LinearSmoothScroller(rv.context) {
                override fun calculateDtToFit(
                    viewStart: Int, viewEnd: Int, boxStart: Int, boxEnd: Int, snapPreference: Int
                ): Int = (boxStart + (boxEnd - boxStart) / 2) -
                        (viewStart + (viewEnd - viewStart) / 2)
            }
            scroller.targetPosition = selected
            rv.layoutManager?.startSmoothScroll(scroller)
        } else {
            rv.post {
                val lm = rv.layoutManager as? LinearLayoutManager ?: return@post
                val offset = ((rv.width - dp(112)) / 2).coerceAtLeast(0)
                lm.scrollToPositionWithOffset(selected, offset)
            }
        }
    }

    private fun activate(position: Int) {
        val a = adapter ?: return
        val context = appContext ?: return
        when (val item = a.itemAt(position)) {
            is Item.Resume -> dismissNow()

            is Item.CloseApp -> {
                val pkg = item.packageName
                scope.launch {
                    val result = RootShell.forceStopAll(listOf(pkg))
                    main.post {
                        if (result.stopped.contains(pkg)) {
                            targetApp = null
                            rebuild()
                        } else {
                            UiUtils.toast(context, context.getString(R.string.overlay_close_failed))
                        }
                    }
                }
            }

            is Item.Game -> {
                val ok = AppScanner.launchApp(context, item.app.packageName)
                if (ok) {
                    dismissNow()
                } else {
                    val uri = context.packageManager
                        .getLaunchIntentForPackage(item.app.packageName)
                        ?.toUri(Intent.URI_INTENT_SCHEME)
                    scope.launch {
                        val rootOk = uri != null && RootShell.startIntentUri(uri)
                        main.post {
                            dismissNow()
                            if (!rootOk) {
                                UiUtils.toast(
                                    context,
                                    context.getString(R.string.launch_error_format, item.title)
                                )
                            }
                        }
                    }
                }
            }

            is Item.Shortcut -> {
                val entry = item.entry
                scope.launch {
                    val result = ShortcutRepository.launch(context, entry)
                    main.post {
                        dismissNow()
                        when (result) {
                            ShortcutLaunchResult.SHORTCUT -> Unit
                            ShortcutLaunchResult.APP_FALLBACK ->
                                UiUtils.toast(context, context.getString(R.string.shortcut_fallback))
                            ShortcutLaunchResult.FAILED ->
                                UiUtils.toast(context, context.getString(R.string.shortcut_error))
                        }
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Teclas (OnKeyListener do root, main thread)
    // ---------------------------------------------------------------------------------------

    fun handleKey(event: KeyEvent): Boolean {
        if (!isShowing) return false
        val keyCode = event.keyCode

        val homeKey = SettingsRepository.settings.value.homeButtonKeyCode
        if (keyCode == homeKey || keyCode == KeyEvent.KEYCODE_HOME) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) dismissNow()
            return true
        }

        if (!isOverlayKey(keyCode)) return false
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (event.action == KeyEvent.ACTION_DOWN) select(selected - 1, smooth = true)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (event.action == KeyEvent.ACTION_DOWN) select(selected + 1, smooth = true)
                return true
            }
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_B -> {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) dismissNow()
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) activate(selected)
                return true
            }
            else -> return true
        }
    }

    private fun isOverlayKey(keyCode: Int): Boolean =
        keyCode in KeyEvent.KEYCODE_BUTTON_A..KeyEvent.KEYCODE_BUTTON_MODE ||
                keyCode in KeyEvent.KEYCODE_BUTTON_1..KeyEvent.KEYCODE_BUTTON_16 ||
                keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
                keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
                keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                keyCode == KeyEvent.KEYCODE_ENTER ||
                keyCode == KeyEvent.KEYCODE_BACK ||
                keyCode == KeyEvent.KEYCODE_HOME

    private fun dp(value: Int): Int {
        val res = appContext?.resources ?: Resources.getSystem()
        return (value * res.displayMetrics.density).toInt()
    }

    // ---------------------------------------------------------------------------------------
    // Adapter da linha horizontal
    // ---------------------------------------------------------------------------------------

    private class OverlayAdapter : RecyclerView.Adapter<OverlayAdapter.Holder>() {
        private val items = mutableListOf<Item>()

        @SuppressLint("NotifyDataSetChanged")
        fun submit(newItems: List<Item>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        fun itemAt(position: Int): Item = items[position]
        fun titleAt(position: Int): String = items.getOrNull(position)?.title ?: ""

        override fun getItemCount(): Int = items.size

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val card: MaterialCardView = view.findViewById(R.id.overlay_card)
            val icon: ImageView = view.findViewById(R.id.overlay_icon)
            val label: TextView = view.findViewById(R.id.overlay_label)

            init {
                view.setOnClickListener {
                    val p = bindingAdapterPosition
                    if (p != RecyclerView.NO_POSITION) {
                        select(p, smooth = true)
                        activate(p)
                    }
                }
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(
                LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_overlay_app, parent, false)
            )

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            holder.label.text = item.title
            holder.icon.setImageDrawable(item.icon)
            val isAction = item is Item.Resume || item is Item.CloseApp
            ImageViewCompat.setImageTintList(
                holder.icon,
                if (isAction) ColorStateList.valueOf(Color.WHITE) else null
            )
            val isSelected = position == selected
            holder.itemView.scaleX = if (isSelected) 1.12f else 1f
            holder.itemView.scaleY = if (isSelected) 1.12f else 1f
            holder.itemView.alpha = if (isSelected) 1f else 0.72f
            holder.card.strokeColor = Color.WHITE
            holder.card.strokeWidth = if (isSelected) dp(2) else 0
        }
    }
}