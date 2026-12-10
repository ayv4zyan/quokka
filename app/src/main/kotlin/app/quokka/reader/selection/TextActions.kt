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
import androidx.core.graphics.drawable.toBitmap

/** Another app's action on text, from Android's text menu (ACTION_PROCESS_TEXT). */
class TextApp(val label: String, val icon: ImageBitmap, val component: ComponentName)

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
