package com.marinov.gametime.logic.shortcuts

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.content.res.XmlResourceParser
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import androidx.core.content.edit
import com.marinov.gametime.logic.apps.AppScanner
import com.marinov.gametime.logic.root.RootShell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.Collator
import java.util.Locale

/**
 * Um atalho salvo no GameTime — equivalente a um atalho colocado na tela inicial de um launcher.
 * A ação é sempre uma Intent serializada em [intentUri] (Intent.URI_INTENT_SCHEME).
 */
data class ShortcutEntry(
    val key: String,
    val packageName: String,
    val label: String,
    val appLabel: String,
    val icon: Drawable?,
    val intentUri: String,
    val exported: Boolean = true,
    /** Nome completo do recurso de ícone ("pkg:drawable/nome"), se o atalho usa um. */
    val iconRes: String? = null,
    /** Arquivo PNG em filesDir/shortcut_icons, se o app devolveu um bitmap. */
    val iconFile: String? = null
) {
    fun buildIntent(): Intent? = try {
        Intent.parseUri(intentUri, Intent.URI_INTENT_SCHEME)
    } catch (_: Exception) {
        null
    }
}

/** Opção exibida no seletor "Adicionar atalho". */
sealed class ShortcutOption {
    abstract val key: String
    abstract val packageName: String
    abstract val label: String
    abstract val appLabel: String
    abstract val icon: Drawable?

    /** Atalho estático (shortcuts.xml do app): pronto para salvar. */
    data class Ready(val entry: ShortcutEntry) : ShortcutOption() {
        override val key: String get() = entry.key
        override val packageName: String get() = entry.packageName
        override val label: String get() = entry.label
        override val appLabel: String get() = entry.appLabel
        override val icon: Drawable? get() = entry.icon
    }

    /** Atividade "Criar atalho" do app (ACTION_CREATE_SHORTCUT): o próprio app pede a configuração. */
    data class Configurable(
        override val key: String,
        override val packageName: String,
        override val label: String,
        override val appLabel: String,
        override val icon: Drawable?,
        val activityName: String
    ) : ShortcutOption()
}

enum class ShortcutLaunchResult { SHORTCUT, APP_FALLBACK, FAILED }

/**
 * Atalhos de apps, como no seletor de atalhos de um launcher:
 *  1) Atalhos estáticos declarados pelo app (meta-data "android.app.shortcuts") — lidos direto do
 *     shortcuts.xml, não exige ser o launcher padrão.
 *  2) Atalhos configuráveis (ACTION_CREATE_SHORTCUT) — o app devolve a Intent/nome/ícone.
 * Intents para atividades não exportadas são abertas com root.
 */
object ShortcutRepository {

    private const val TAG = "GameTimeShortcuts"
    private const val PREFS = "gametime_shortcuts"
    private const val KEY_ENTRIES = "entries"
    private const val KEY_ORDER = "shortcut_order"
    private const val ICON_DIR = "shortcut_icons"
    private const val ICON_MAX_PX = 256
    private const val META_SHORTCUTS = "android.app.shortcuts"
    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

    /** true = lista também apps de sistema (Configurações, Câmera...). */
    private const val INCLUDE_SYSTEM_APPS = false

    @Volatile private var initialized = false
    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private val _saved = MutableStateFlow<List<ShortcutEntry>>(emptyList())
    val saved: StateFlow<List<ShortcutEntry>> = _saved.asStateFlow()

    private val collator = Collator.getInstance(Locale.forLanguageTag("pt-BR")).apply {
        strength = Collator.SECONDARY
    }

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            appContext = context.applicationContext
            prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            initialized = true
            scope.launch {
                mutex.withLock {
                    loadAndEmit()
                    cleanupOrphanIcons()
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Listagem (seletor "Adicionar")
    // ---------------------------------------------------------------------------------------

    /** Atalhos estáticos + atividades "Criar atalho" dos apps. Rodar em IO. */
    fun availableShortcuts(context: Context): List<ShortcutOption> {
        val pm = context.packageManager
        val result = LinkedHashMap<String, ShortcutOption>()
        scanStaticShortcuts(context, pm, result)
        scanCreateShortcutActivities(context, pm, result)
        return result.values.sortedWith(compareBy(collator) { "${it.appLabel} ${it.label}" })
    }

    /**
     * Opções do seletor sem o que já está salvo: some o atalho com a mesma chave ou com a
     * mesma Intent de destino. Configuradores continuam aparecendo (geram atalhos diferentes).
     * Rodar em IO.
     */
    suspend fun availableShortcutsForPicker(context: Context): List<ShortcutOption> {
        init(context)
        val (savedKeys, savedIntents) = mutex.withLock {
            val entries = readEntries()
            entries.mapTo(HashSet()) { it.key } to entries.mapTo(HashSet()) { it.intentUri }
        }
        return availableShortcuts(context).filter { option ->
            when (option) {
                is ShortcutOption.Ready ->
                    option.entry.key !in savedKeys && option.entry.intentUri !in savedIntents
                is ShortcutOption.Configurable -> option.key !in savedKeys
            }
        }
    }

    private fun isAllowedApp(app: ApplicationInfo): Boolean =
        INCLUDE_SYSTEM_APPS || AppScanner.isUserApp(app)

    @Suppress("DEPRECATION")
    private fun scanStaticShortcuts(
        context: Context,
        pm: PackageManager,
        out: MutableMap<String, ShortcutOption>
    ) {
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = try {
            pm.queryIntentActivities(launcherIntent, PackageManager.GET_META_DATA)
        } catch (_: Exception) {
            emptyList()
        }
        for (info in resolved) {
            val activity = info.activityInfo ?: continue
            val app = activity.applicationInfo ?: continue
            if (app.packageName == context.packageName || !isAllowedApp(app)) continue
            val xmlRes = activity.metaData?.getInt(META_SHORTCUTS, 0) ?: 0
            if (xmlRes == 0) continue
            val appLabel = app.loadLabel(pm).toString()
            for (entry in parseStaticShortcuts(context, pm, app, appLabel, xmlRes)) {
                if (!out.containsKey(entry.key)) out[entry.key] = ShortcutOption.Ready(entry)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun scanCreateShortcutActivities(
        context: Context,
        pm: PackageManager,
        out: MutableMap<String, ShortcutOption>
    ) {
        val resolved = try {
            pm.queryIntentActivities(Intent(Intent.ACTION_CREATE_SHORTCUT), 0)
        } catch (_: Exception) {
            emptyList()
        }
        for (info in resolved) {
            val activity = info.activityInfo ?: continue
            if (!activity.exported) continue
            val app = activity.applicationInfo ?: continue
            if (app.packageName == context.packageName || !isAllowedApp(app)) continue
            val appLabel = app.loadLabel(pm).toString()
            val fallbackLabel = activity.name.substringAfterLast('.')
            val rawLabel = try {
                info.loadLabel(pm).toString()
            } catch (_: Exception) {
                fallbackLabel
            }
            val label = rawLabel.ifBlank { fallbackLabel }
            val icon = try { info.loadIcon(pm) } catch (_: Exception) { null }
            val key = "${app.packageName}/create:${activity.name}"
            if (!out.containsKey(key)) {
                out[key] = ShortcutOption.Configurable(
                    key = key,
                    packageName = app.packageName,
                    label = label,
                    appLabel = appLabel,
                    icon = icon,
                    activityName = activity.name
                )
            }
        }
    }

    /** Lê o shortcuts.xml de um app (atalhos estáticos que o launcher mostraria no long-press). */
    private fun parseStaticShortcuts(
        context: Context,
        pm: PackageManager,
        app: ApplicationInfo,
        appLabel: String,
        xmlRes: Int
    ): List<ShortcutEntry> {
        val result = mutableListOf<ShortcutEntry>()
        val res = try { pm.getResourcesForApplication(app) } catch (_: Exception) { return result }
        val parser = try { res.getXml(xmlRes) } catch (_: Exception) { return result }
        try {
            var inShortcut = false
            var id: String? = null
            var label: String? = null
            var iconId = 0
            var enabled = true
            var intent: Intent? = null

            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "shortcut" -> {
                            inShortcut = true
                            id = parser.getAttributeValue(ANDROID_NS, "shortcutId")
                            label = readString(res, parser, "shortcutShortLabel")
                            iconId = parser.getAttributeResourceValue(ANDROID_NS, "icon", 0)
                            enabled = parser.getAttributeBooleanValue(ANDROID_NS, "enabled", true)
                            intent = null
                        }
                        "intent" -> if (inShortcut) {
                            // Vários <intent> = pilha de navegação; o último é o destino real.
                            val parsed = try {
                                Intent.parseIntent(res, parser, parser)
                            } catch (_: Exception) {
                                null
                            }
                            if (parsed != null) intent = parsed
                        }
                    }
                    XmlPullParser.END_TAG -> if (parser.name == "shortcut" && inShortcut) {
                        inShortcut = false
                        val target = intent
                        val shortcutId = id
                        if (enabled && target != null && !shortcutId.isNullOrBlank()) {
                            if (target.component == null && target.`package` == null) {
                                target.setPackage(app.packageName)
                            }
                            if (target.action == null) target.action = Intent.ACTION_VIEW
                            val iconName = if (iconId != 0) {
                                try { res.getResourceName(iconId) } catch (_: Exception) { null }
                            } else null
                            val entry = ShortcutEntry(
                                key = "${app.packageName}/static:$shortcutId",
                                packageName = app.packageName,
                                label = label?.takeIf { it.isNotBlank() } ?: shortcutId,
                                appLabel = appLabel,
                                icon = null,
                                intentUri = target.toUri(Intent.URI_INTENT_SCHEME),
                                exported = target.component?.let { isExported(pm, it) } ?: true,
                                iconRes = iconName
                            )
                            result += entry.copy(icon = resolveIcon(context, entry))
                        }
                    }
                }
                event = parser.next()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Falha ao ler shortcuts.xml de ${app.packageName}", e)
        } finally {
            parser.close()
        }
        return result
    }

    private fun readString(res: Resources, parser: XmlResourceParser, name: String): String? {
        val refId = parser.getAttributeResourceValue(ANDROID_NS, name, 0)
        if (refId != 0) {
            return try { res.getString(refId) } catch (_: Exception) { null }
        }
        return parser.getAttributeValue(ANDROID_NS, name)
    }

    private fun isExported(pm: PackageManager, component: ComponentName): Boolean = try {
        pm.getActivityInfo(component, 0).exported
    } catch (_: Exception) {
        true
    }

    // ---------------------------------------------------------------------------------------
    // Operações
    // ---------------------------------------------------------------------------------------

    /** Adiciona um atalho. [iconBitmap] (opcional) é gravado em disco para atalhos criados. */
    fun add(context: Context, entry: ShortcutEntry, iconBitmap: Bitmap? = null) {
        init(context)
        scope.launch {
            mutex.withLock {
                val entries = readEntries().toMutableList()
                if (entries.none { it.key == entry.key }) {
                    val iconFile = entry.iconFile
                    if (iconBitmap != null && iconFile != null) writeIconFile(iconFile, iconBitmap)
                    entries.add(entry)
                    writeEntries(entries)
                }
                loadAndEmit()
            }
        }
    }

    /**
     * Salva o resultado de uma atividade ACTION_CREATE_SHORTCUT (Intent + nome + ícone).
     * Retorna a entrada criada (para exibir o nome em um toast).
     */
    fun addCreated(
        context: Context,
        source: ShortcutOption.Configurable,
        shortcutIntent: Intent,
        name: String?,
        iconBitmap: Bitmap?,
        iconResource: Intent.ShortcutIconResource?
    ): ShortcutEntry {
        init(context)
        val uri = shortcutIntent.toUri(Intent.URI_INTENT_SCHEME)
        val hash = sha1(uri).take(16)
        val entry = ShortcutEntry(
            key = "${source.packageName}/custom:$hash",
            packageName = source.packageName,
            label = name?.takeIf { it.isNotBlank() } ?: source.label,
            appLabel = source.appLabel,
            icon = null,
            intentUri = uri,
            exported = shortcutIntent.component
                ?.let { isExported(context.packageManager, it) } ?: true,
            iconRes = if (iconBitmap == null) iconResource?.resourceName else null,
            iconFile = if (iconBitmap != null) "$hash.png" else null
        )
        add(context, entry, iconBitmap)
        return entry
    }

    fun remove(context: Context, entry: ShortcutEntry) {
        init(context)
        scope.launch {
            mutex.withLock {
                writeEntries(readEntries().filterNot { it.key == entry.key })
                writeOrder(readOrder().filter { it != entry.key })
                loadAndEmit()
            }
        }
    }

    /** Persiste a ordem da grade (chaves dos atalhos). */
    fun saveOrder(keys: List<String>) {
        if (!initialized) return
        synchronized(this) { writeOrder(keys) }
        scope.launch {
            mutex.withLock {
                val current = _saved.value
                val byKey = current.associateBy { it.key }
                val keySet = keys.toHashSet()
                _saved.value = keys.mapNotNull { byKey[it] } + current.filter { it.key !in keySet }
            }
        }
    }

    /** Abre o atalho. Intent normal → root (atividade não exportada) → app de origem. */
    fun launch(context: Context, entry: ShortcutEntry): ShortcutLaunchResult {
        val intent = entry.buildIntent()
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
                return ShortcutLaunchResult.SHORTCUT
            } catch (e: Exception) {
                Log.w(TAG, "startActivity falhou; tentando root", e)
            }
            if (RootShell.isRootAvailable() &&
                RootShell.startIntentUri(intent.toUri(Intent.URI_INTENT_SCHEME))
            ) {
                return ShortcutLaunchResult.SHORTCUT
            }
        }
        return if (AppScanner.launchApp(context, entry.packageName)) {
            ShortcutLaunchResult.APP_FALLBACK
        } else {
            ShortcutLaunchResult.FAILED
        }
    }

    /** Remove atalhos de apps desinstalados ou atividades que deixaram de existir. */
    suspend fun pruneUninstalledNow() {
        if (!initialized) return
        mutex.withLock {
            val pm = appContext.packageManager
            val entries = readEntries()
            val kept = entries.filter { isStillValid(pm, it) }
            if (kept.size != entries.size) {
                writeEntries(kept)
                val keptKeys = kept.mapTo(HashSet()) { it.key }
                writeOrder(readOrder().filter { it in keptKeys })
            }
            loadAndEmit()
            cleanupOrphanIcons()
        }
    }

    private fun isStillValid(pm: PackageManager, entry: ShortcutEntry): Boolean = try {
        val component = entry.buildIntent()?.component
        if (component != null) pm.getActivityInfo(component, 0)
        else pm.getApplicationInfo(entry.packageName, 0)
        true
    } catch (_: Exception) {
        false
    }

    // ---------------------------------------------------------------------------------------
    // Internals (sempre sob mutex, em IO)
    // ---------------------------------------------------------------------------------------

    private fun loadAndEmit() {
        val pm = appContext.packageManager
        val entries = readEntries().map { entry ->
            val component = entry.buildIntent()?.component
            val exported = component?.let {
                try { pm.getActivityInfo(it, 0).exported } catch (_: Exception) { null }
            } ?: entry.exported
            entry.copy(
                icon = resolveIcon(appContext, entry),
                exported = exported,
                appLabel = AppScanner.appLabel(appContext, entry.packageName) ?: entry.appLabel
            )
        }
        val order = readOrder()
        val byKey = entries.associateBy { it.key }
        val validOrder = order.filter { it in byKey }
        if (validOrder.size != order.size) writeOrder(validOrder)
        val orderSet = order.toHashSet()
        val rest = entries.filter { it.key !in orderSet }
            .sortedWith(compareBy(collator) { it.label })
        _saved.value = validOrder.mapNotNull { byKey[it] } + rest
    }

    /** Ícone: bitmap salvo → recurso do app → ícone da atividade → ícone do app. */
    private fun resolveIcon(context: Context, entry: ShortcutEntry): Drawable? {
        val pm = context.packageManager
        entry.iconFile?.let { name ->
            val file = File(iconDir(context), name)
            if (file.exists()) {
                val bitmap = try {
                    BitmapFactory.decodeFile(file.absolutePath)
                } catch (_: Exception) {
                    null
                }
                if (bitmap != null) return BitmapDrawable(context.resources, bitmap)
            }
        }
        entry.iconRes?.let { resName ->
            val pkg = resName.substringBefore(':', "")
            if (pkg.isNotEmpty()) {
                try {
                    val id = pm.getResourcesForApplication(pkg).getIdentifier(resName, null, null)
                    if (id != 0) pm.getDrawable(pkg, id, null)?.let { return it }
                } catch (_: Exception) {
                }
            }
        }
        val component = entry.buildIntent()?.component
        if (component != null) {
            try {
                return pm.getActivityInfo(component, 0).loadIcon(pm)
            } catch (_: Exception) {
            }
        }
        return AppScanner.appIcon(context, entry.packageName)
    }

    private fun iconDir(context: Context): File =
        File(context.filesDir, ICON_DIR).apply { mkdirs() }

    private fun writeIconFile(name: String, source: Bitmap) {
        try {
            val longest = maxOf(source.width, source.height)
            val bitmap = if (longest > ICON_MAX_PX) {
                val scale = ICON_MAX_PX.toFloat() / longest
                Bitmap.createScaledBitmap(
                    source,
                    (source.width * scale).toInt().coerceAtLeast(1),
                    (source.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else source
            FileOutputStream(File(iconDir(appContext), name)).use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Falha ao gravar ícone $name", e)
        }
    }

    /** Apaga PNGs que não pertencem mais a nenhum atalho salvo. */
    private fun cleanupOrphanIcons() {
        try {
            val used = readEntries().mapNotNull { it.iconFile }.toHashSet()
            iconDir(appContext).listFiles()?.forEach { file ->
                if (file.name !in used) file.delete()
            }
        } catch (_: Exception) {
        }
    }

    private fun sha1(text: String): String =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private fun readEntries(): List<ShortcutEntry> {
        val raw = prefs.getString(KEY_ENTRIES, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val obj = array.optJSONObject(i) ?: return@mapNotNull null
                val pkg = obj.optString("pkg")
                if (pkg.isEmpty()) return@mapNotNull null
                val legacyActivity = obj.optString("activity")
                // Entradas antigas (só pkg + atividade) viram uma Intent explícita equivalente.
                val intentUri = obj.optString("intent").ifEmpty {
                    if (legacyActivity.isEmpty()) return@mapNotNull null
                    Intent(Intent.ACTION_MAIN)
                        .setComponent(ComponentName(pkg, legacyActivity))
                        .toUri(Intent.URI_INTENT_SCHEME)
                }
                val key = obj.optString("key").ifEmpty { "$pkg/$legacyActivity" }
                ShortcutEntry(
                    key = key,
                    packageName = pkg,
                    label = obj.optString("label")
                        .ifEmpty { legacyActivity.substringAfterLast('.').ifEmpty { pkg } },
                    appLabel = obj.optString("appLabel").ifEmpty { pkg },
                    icon = null,
                    intentUri = intentUri,
                    exported = obj.optBoolean("exported", true),
                    iconRes = obj.optString("iconRes").ifEmpty { null },
                    iconFile = obj.optString("iconFile").ifEmpty { null }
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeEntries(entries: List<ShortcutEntry>) {
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(
                JSONObject()
                    .put("key", entry.key)
                    .put("pkg", entry.packageName)
                    .put("label", entry.label)
                    .put("appLabel", entry.appLabel)
                    .put("exported", entry.exported)
                    .put("intent", entry.intentUri)
                    .put("iconRes", entry.iconRes ?: "")
                    .put("iconFile", entry.iconFile ?: "")
            )
        }
        prefs.edit { putString(KEY_ENTRIES, array.toString()) }
    }

    private fun readOrder(): List<String> {
        val raw = prefs.getString(KEY_ORDER, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).map { array.getString(it) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeOrder(keys: List<String>) {
        val array = JSONArray()
        keys.forEach { array.put(it) }
        prefs.edit { putString(KEY_ORDER, array.toString()) }
    }
}