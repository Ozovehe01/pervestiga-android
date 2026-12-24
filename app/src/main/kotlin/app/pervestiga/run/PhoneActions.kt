package app.pervestiga.run

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import app.pervestiga.R
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.reachable
import app.pervestiga.engine.PhoneOpens
import app.pervestiga.engine.PhoneSaid
import app.pervestiga.ui.PageOver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * What the terminal's Linux needs of the phone around it, and nothing else: the phone's own files, which the user
 * lets the app have on Android's page for it, and pages and files opened from a command (a sign-in, a server on
 * this phone: engine PhoneBridge.kt).
 */
class PhoneActions(private val app: Context) : PhoneOpens {
    override suspend fun open(what: List<String>, file: (String) -> File): PhoneSaid {
        for (w in what.filter(String::isNotBlank).ifEmpty { throw FriendlyException("Say what to open.") }) {
            val link = Uri.parse(w)
            if (link.scheme != null && link.scheme != "file" && !file(w).exists()) { if (!page(Uri.parse(reachable(w)))) show(Intent(Intent.ACTION_VIEW, link)) }
            else shared(file(if (link.scheme == "file") link.path.orEmpty() else w)).let { u -> show(Intent(Intent.ACTION_VIEW).setDataAndType(u, app.contentResolver.getType(u) ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
        }
        return PhoneSaid("Opened.")
    }

    /** A file of the Linux as other apps may open it: a copy, so they see that one and nothing else. */
    private fun shared(f: File): Uri {
        if (!f.isFile) throw FriendlyException("There is no file ${f.name}.")
        val to = File(File(app.cacheDir, "shared/${counter.getAndIncrement()}").apply { mkdirs() }, f.name)
        f.copyTo(to, overwrite = true)
        return FileProvider.getUriForFile(app, "${app.packageName}.files", to)
    }

    private suspend fun <T> main(block: () -> T): T = withContext(Dispatchers.Main) { block() }

    /** A web page, over the app when that is what is on the screen. */
    private suspend fun page(link: Uri) = (link.scheme == "http" || link.scheme == "https") && inFront() && main { runCatching { PageOver.open(link, app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) }.getOrDefault(false) }

    /** Has Android ask for the phone's files, and waits for the answer. */
    private suspend fun files() {
        if (Build.VERSION.SDK_INT >= 30) answered()
        else if (ContextCompat.checkSelfPermission(app, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) PhoneActivity.ask(app, ::show, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        PhoneMachines.filesOpened(app)
    }

    /** Shows Android's page and waits for the answer: allowed, or come back from without it. */
    private suspend fun answered() {
        var seen = inFront() // else it waits in a notification, and is shown once they are here
        filesPage()
        var away = false
        withTimeoutOrNull(300_000) {
            while (!allFiles(app)) {
                delay(300)
                if (!inFront()) away = true
                else if (away) { if (seen) { delay(1_500); if (inFront()) break } else { filesPage(); seen = true; away = false } }
            }
        }
        if (!allFiles(app)) return
        PhoneMachines.filesOpened(app)
        // A moment to see the switch go on, then back to what was waiting for it.
        delay(500); main { PageOver.back() }
    }

    /** Android's page where the user lets the app have all the phone's files. It opens over the app, so Back is the terminal again. */
    private suspend fun filesPage() {
        val one = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.fromParts("package", app.packageName, null))
        // Some phones have only the list of apps.
        if (!(inFront() && main { PageOver.over(one) || PageOver.over(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) })) show(one)
    }

    private fun inFront() = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND

    /** Opens a screen; with the app out of sight Android won't, so it waits in a notification. */
    private fun show(i: Intent) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            if (inFront()) app.startActivity(i)
            else post("Tap to go on with what the terminal asked for", PendingIntent.getActivity(app, counter.getAndIncrement(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT))
        } catch (_: android.content.ActivityNotFoundException) { throw FriendlyException("No app on this phone can open that.") }
        catch (_: SecurityException) { throw FriendlyException("Android doesn’t let an app open that.") }
    }

    private fun post(text: String, open: PendingIntent) {
        val nm = app.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "From the terminal", NotificationManager.IMPORTANCE_HIGH))
        nm.notify("phone", counter.getAndIncrement(), NotificationCompat.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_notification).setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentTitle(text).setContentIntent(open).setAutoCancel(true).build())
    }

    companion object {
        private const val CHANNEL = "terminal"
        private val counter = AtomicInteger(100)
        private val asking = Mutex()

        /**
         * Android asks the user for the phone's files, and this waits for the answer: whenever they are [needed], or
         * once, when the user first uses the terminal. [now]: called as it asks.
         */
        suspend fun askFiles(app: Context, needed: Boolean, now: () -> Unit = {}) {
            val prefs = app.getSharedPreferences("pervestiga", Context.MODE_PRIVATE)
            fun asked() = prefs.getBoolean("asked_files", false)
            if (allFiles(app) || (!needed && asked())) return
            // Several at once are one question.
            asking.withLock {
                if (allFiles(app) || (!needed && asked())) return
                prefs.edit().putBoolean("asked_files", true).apply()
                now()
                try { PhoneActions(app).files() } catch (_: FriendlyException) {}
            }
        }

        /** Whether the user has let the app see all the phone's files. */
        fun allFiles(app: Context) = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else ContextCompat.checkSelfPermission(app, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }
}
