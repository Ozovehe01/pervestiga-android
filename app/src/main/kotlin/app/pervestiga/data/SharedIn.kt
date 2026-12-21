package app.pervestiga.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Files another app shared to Pervestiga, waiting for the user's word on the Data screen (ui/DataScreen.kt). */
object SharedIn {
    private val _files = MutableStateFlow<List<Uri>>(emptyList())
    val files: StateFlow<List<Uri>> = _files

    /** Only files another app hands over: never a path, or one of this app's own files, which would let another app have them uploaded. */
    fun accept(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND && intent?.action != Intent.ACTION_SEND_MULTIPLE) return
        val all = if (intent.action == Intent.ACTION_SEND) listOfNotNull(androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            else androidx.core.content.IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        val theirs = all.filter { it.scheme == "content" && it.authority?.substringAfterLast('@')?.startsWith(context.packageName) == false }.take(20)
        if (theirs.isNotEmpty()) _files.value = theirs
    }

    fun take(): List<Uri> = _files.value.also { _files.value = emptyList() }
}
