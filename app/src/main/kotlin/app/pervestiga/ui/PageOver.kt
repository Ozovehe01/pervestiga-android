package app.pervestiga.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.ui.platform.UriHandler
import java.lang.ref.WeakReference

/**
 * Web pages from the terminal (a server on this phone, a sign-in) open over the app and not away from it: the phone's
 * own browser draws them there, as a Custom Tab, and closing one is back in the terminal as it was. A browser that
 * can't do that opens them as it always does. Asked for by the intent alone, so the app has no browser of its own.
 */
object PageOver {
    /** The app's screen while it is in front, for what opens a page without one (run/PhoneActions.kt). */
    private var front = WeakReference<Activity>(null)
    /** A page is open over the app. */
    private var over = false

    fun shown(a: Activity) { front = WeakReference(a); over = false }
    fun gone(a: Activity) { if (front.get() === a && !over) front.clear() }

    fun intent(page: Uri, dark: Boolean): Intent = Intent(Intent.ACTION_VIEW, page).apply {
        if (page.scheme == "http" || page.scheme == "https") {
            putExtras(Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) })
            putExtra("android.support.customtabs.extra.TITLE_VISIBILITY", 1)
            putExtra("androidx.browser.customtabs.extra.COLOR_SCHEME", if (dark) 2 else 1)
        }
    }

    /** Opens it; false when there is nothing in front to open it over. */
    fun open(page: Uri, dark: Boolean, from: Context? = front.get()): Boolean {
        val a = from?.activity() ?: return false
        a.startActivity(intent(page, dark))
        over = true
        return true
    }

    /** A page of Android's own, over the app; false when that can't be. */
    fun over(page: Intent): Boolean = front.get()?.let { a -> runCatching { a.startActivity(page); over = true }.isSuccess } == true

    /** Back to the app from one that is over it. */
    fun back() { front.get()?.let(::close) }

    /** What the page was for is done: back to the app, if a page is still over it. */
    fun close(from: Context) {
        val a = from.activity() ?: return
        if (over) runCatching { a.startActivity(Intent(a, a.javaClass).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
    }

    private tailrec fun Context.activity(): Activity? = when (this) { is Activity -> this; is ContextWrapper -> baseContext.activity(); else -> null }
}

/** Links of the terminal's. */
internal class PagesOver(private val context: Context, private val dark: Boolean, private val otherwise: UriHandler) : UriHandler {
    override fun openUri(uri: String) { if (!PageOver.open(Uri.parse(uri), dark, context)) otherwise.openUri(uri) }
}
