package app.quokka.reader.selection

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Another app's action on text, from Android's text menu (ACTION_PROCESS_TEXT). */
class TextApp(val label: String, val icon: ImageBitmap, val component: ComponentName)

/**
 * The phone's text actions, queried once off the main thread and kept ready so the selection
 * sheet opens without waiting on the package manager or decoding app icons on every word.
 */
class TextAppsCache(
    private val locales: () -> String,
    private val load: (Int) -> TextApps,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    constructor(context: Context) : this(
        locales = { context.resources.configuration.locales.toLanguageTags() },
        load = { iconSize -> TextApps.query(context, iconSize) },
    )

    private data class Key(val iconSize: Int, val locales: String)
    private data class Entry(val key: Key, val apps: TextApps)

    private val lock = Any()

    @Volatile
    private var cached: Entry? = null
    private var inFlightKey: Key? = null
    private var inFlight: CompletableDeferred<TextApps>? = null

    /** The cached apps for [iconSize] when already ready, or null before the first query finishes. */
    fun peek(iconSize: Int): TextApps? = cached?.takeIf { it.key == key(iconSize) }?.apps

    /** Returns the apps for [iconSize], using the cache when ready and sharing any in-flight query. */
    suspend fun get(iconSize: Int): TextApps {
        val want = key(iconSize)
        cached?.takeIf { it.key == want }?.let { return it.apps }
        return start(want).await()
    }

    /** Queries the apps for [iconSize] in the background when they aren't cached yet. */
    fun warm(iconSize: Int) {
        val want = key(iconSize)
        if (cached?.key == want) return
        start(want)
    }

    /** Queries the apps for [iconSize] again in the background; selections keep using the cached ones meanwhile. */
    fun refresh(iconSize: Int) {
        start(key(iconSize), force = true)
    }

    private fun key(iconSize: Int) = Key(iconSize, locales())

    private fun start(want: Key, force: Boolean = false): CompletableDeferred<TextApps> {
        val (deferred, launch) = synchronized(lock) {
            val running = inFlight
            if (!force && running != null && inFlightKey == want) {
                running to false
            } else {
                val created = CompletableDeferred<TextApps>()
                inFlightKey = want
                inFlight = created
                created to true
            }
        }
        if (launch) {
            scope.launch {
                try {
                    val apps = load(want.iconSize)
                    synchronized(lock) {
                        cached = Entry(want, apps)
                        if (inFlight === deferred) {
                            inFlight = null
                            inFlightKey = null
                        }
                    }
                    deferred.complete(apps)
                } catch (t: Throwable) {
                    synchronized(lock) {
                        if (inFlight === deferred) {
                            inFlight = null
                            inFlightKey = null
                        }
                    }
                    deferred.completeExceptionally(t)
                }
            }
        }
        return deferred
    }
}

/**
 * What the phone's apps do with selected text: the app that translates, and every other text
 * action they offer, so nothing Android would show is lost.
 */
class TextApps(private val translator: ComponentName?, private val systemTranslate: Boolean, val others: List<TextApp>) {
    val canTranslate get() = translator != null || systemTranslate

    /** Translates [text]: in Google Translate's own text action when it is installed, otherwise in whatever app translates. */
    fun translate(context: Context, text: String) {
        val intent = if (translator != null) processText(translator, text) else Intent(Intent.ACTION_TRANSLATE).putExtra(Intent.EXTRA_TEXT, text)
        start(context, intent)
    }

    fun open(context: Context, app: TextApp, text: String) = start(context, processText(app.component, text))

    companion object {
        val ICON_SIZE = 24.dp
        private const val GOOGLE_TRANSLATE = "com.google.android.apps.translate"

        /** Asks the package manager, which takes a moment, so off the main thread. Icons are [iconSize] pixels square. */
        fun query(context: Context, iconSize: Int): TextApps {
            val packages = context.packageManager
            val actions = packages.queryIntentActivities(Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain"), 0)
                .filter { it.activityInfo.exported && it.activityInfo.packageName != context.packageName }
            val google = actions.firstOrNull { it.activityInfo.packageName == GOOGLE_TRANSLATE }
            val systemTranslate = packages.resolveActivity(Intent(Intent.ACTION_TRANSLATE), PackageManager.MATCH_DEFAULT_ONLY) != null
            val others = actions.filter { it !== google }.map {
                TextApp(
                    label = it.loadLabel(packages).toString(),
                    icon = it.loadIcon(packages).toBitmap(iconSize, iconSize).asImageBitmap(),
                    component = ComponentName(it.activityInfo.packageName, it.activityInfo.name),
                )
            }
            return TextApps(google?.let { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }, systemTranslate, others)
        }

        fun copy(context: Context, label: String, text: String) {
            // Android shows its own confirmation of what was copied.
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
        }

        /** Shares [message] through Android's share sheet; [subject] names the book for apps that use one, like mail. */
        fun share(context: Context, message: String, subject: String) {
            val send = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, message)
                .putExtra(Intent.EXTRA_SUBJECT, subject)
            start(context, Intent.createChooser(send, null))
        }

        private fun processText(component: ComponentName, text: String) = Intent(Intent.ACTION_PROCESS_TEXT)
            .setComponent(component)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_PROCESS_TEXT, text)
            .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)

        private fun start(context: Context, intent: Intent) {
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                // The app was removed after the sheet listed it; the tap does nothing.
            }
        }
    }
}
