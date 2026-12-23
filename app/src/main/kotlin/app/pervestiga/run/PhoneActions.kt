package app.pervestiga.run

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import app.pervestiga.R
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.reachable
import app.pervestiga.engine.PhoneCommands
import app.pervestiga.engine.PhoneSaid
import app.pervestiga.data.Backend
import app.pervestiga.ui.PageOver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * The phone, for the `phone` command in its Linux (engine PhoneBridge.kt), whoever types it. What goes out in the
 * user's name (a call, a message, a share) opens Android's own screen for them to send. What is private (contacts,
 * the calendar, where they are, the clipboard, a recording) is asked of them each time the Assistant wants it.
 * The whole screen (`phone control`) goes through Android's wireless debugging, which only the user can pair.
 */
class PhoneActions(private val app: Context) : PhoneCommands {
    private class Command(val use: String, val does: String, val private: String? = null, val run: suspend PhoneActions.(List<String>, (String) -> File) -> String)

    override suspend fun run(args: List<String>, asked: Boolean, file: (String) -> File): PhoneSaid {
        val name = args.firstOrNull() ?: "help"
        if (name == "help") return PhoneSaid(help())
        val c = commands[name] ?: throw FriendlyException("The phone doesn’t know “$name”. phone help lists what it can do.")
        if (!asked && c.private != null && !PhoneActivity.ask(app, ::show) { putExtra("question", c.private) }) throw FriendlyException("The user didn’t allow it. Go on without it, or ask them.")
        return PhoneSaid(c.run(this, args.drop(1), file))
    }

    private fun help() = "What the phone can do:\n" + commands.entries.filter { it.value.does.isNotEmpty() }.joinToString("\n") { (n, c) -> "  phone ${"$n ${c.use}".padEnd(26)} ${c.does}" } +
        "\n\nThe whole screen, in any app, once you have turned it on with: phone control\n" +
        listOf("screen" to "what is on it, with where to tap", "shot FILE.png" to "a picture of it", "tap X Y | \"WORDS\"" to "tap a place, or what says WORDS", "hold X Y" to "press and hold", "swipe X Y X2 Y2" to "swipe or scroll", "type WORDS" to "type into the box that is chosen",
            "key back|home|recents|enter|…" to "press a key", "sh COMMAND" to "a command as Android’s own shell (pm, am, dumpsys, settings, input…)").joinToString("\n") { (u, d) -> "  phone ${u.padEnd(26)} $d" } +
        "\n\nA - stands for what is piped in: git log | phone share -"

    private val commands: Map<String, Command> = mapOf(
        "open" to Command("LINK|FILE", "open it in the app for it") { a, file ->
            val what = need(a, "a link or a file")
            val link = Uri.parse(what)
            if (link.scheme != null && link.scheme != "file" && !File(what).exists()) { if (!page(Uri.parse(reachable(what)))) show(Intent(Intent.ACTION_VIEW, link)) } else shared(file(link.path ?: what)).let { u -> show(Intent(Intent.ACTION_VIEW).setDataAndType(u, type(u)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            "Opened."
        },
        "share" to Command("FILE…|WORDS", "send it with any app: you choose which") { a, file ->
            val files = a.map(file).takeIf { f -> f.isNotEmpty() && f.all(File::isFile) }
            val send = if (files != null) {
                val uris = ArrayList(files.map(::shared))
                (if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]) else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris))
                    .setType(uris.map(::type).distinct().singleOrNull() ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } } }
            } else Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, words(a, "a file, or the words"))
            show(Intent.createChooser(send, null)); "Choose where it goes on the phone."
        },
        "copy" to Command("WORDS", "to the phone’s clipboard") { a, _ -> main { clip().setPrimaryClip(ClipData.newPlainText("", words(a, "what to copy"))) }; "Copied." },
        "paste" to Command("", "what the clipboard holds", "read what you last copied") { _, _ -> main { clip().primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(app)?.toString() } ?: throw FriendlyException("The clipboard is empty, or Pervestiga isn’t the app on the screen: Android shows it only then.") },
        "notify" to Command("WORDS", "a notification") { a, _ -> post(words(a, "what it says")); "Shown." },
        "say" to Command("WORDS", "read aloud") { a, _ -> say(words(a, "what to say")); "" },
        "photo" to Command("[FILE.jpg]", "take one with the camera", "take a photo with your camera") { a, file ->
            val name = a.firstOrNull() ?: "photo-${stamp()}.jpg"
            val f = File(File(app.cacheDir, "shared").apply { mkdirs() }, "photo-${counter.getAndIncrement()}.jpg").apply { delete() }
            val ok = PhoneActivity.ask(app, ::show) { putExtra("photo", FileProvider.getUriForFile(app, "${app.packageName}.files", f).toString()) }
            if (!ok || f.length() == 0L) throw FriendlyException("No photo was taken.")
            f.copyTo(file(name).also { it.absoluteFile.parentFile?.mkdirs() }, overwrite = true); f.delete()
            "Saved as $name"
        },
        "record" to Command("SECONDS [FILE.m4a]", "sound from the microphone", "record sound with the microphone") { a, file ->
            val s = need(a, "how many seconds").toIntOrNull()?.takeIf { it in 1..3600 } ?: throw FriendlyException("Say how many seconds, up to 3600.")
            val name = a.getOrNull(1) ?: "sound-${stamp()}.m4a"
            allowed("the microphone", Manifest.permission.RECORD_AUDIO)
            val to = file(name).also { it.absoluteFile.parentFile?.mkdirs() }
            @Suppress("DEPRECATION") val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(app) else MediaRecorder()
            try {
                r.setAudioSource(MediaRecorder.AudioSource.MIC); r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4); r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                r.setAudioEncodingBitRate(128_000); r.setAudioSamplingRate(44_100); r.setOutputFile(to.path); r.prepare(); r.start()
                delay(s * 1000L); r.stop()
            } finally { r.release() }
            "Saved as $name"
        },
        "play" to Command("FILE", "a sound") { a, file ->
            val p = MediaPlayer()
            try { p.setDataSource(file(need(a, "a sound file")).path); p.prepare(); p.start(); while (p.isPlaying) delay(200) } finally { p.release() }
            ""
        },
        "call" to Command("NUMBER", "ready in the dialler: you tap call") { a, _ -> show(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", need(a, "a number"), null))); "Ready to call on the phone." },
        "sms" to Command("NUMBER WORDS", "a message, ready for you to send") { a, _ -> show(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", need(a, "a number"), null)).putExtra("sms_body", a.drop(1).joinToString(" "))); "Ready to send on the phone." },
        "mail" to Command("ADDRESS SUBJECT WORDS", "an email, ready for you to send") { a, _ ->
            show(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).putExtra(Intent.EXTRA_EMAIL, arrayOf(need(a, "an address"))).putExtra(Intent.EXTRA_SUBJECT, a.getOrElse(1) { "" }).putExtra(Intent.EXTRA_TEXT, a.drop(2).joinToString(" "))); "Ready to send on the phone."
        },
        "contacts" to Command("[NAME]", "names and numbers", "look in your contacts") { a, _ ->
            allowed("your contacts", Manifest.permission.READ_CONTACTS)
            rows(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, listOf("display_name", "data1"), "display_name LIKE ?", arrayOf("%${a.joinToString(" ")}%"), "display_name").distinct().ifEmpty { listOf("No one by that name.") }.joinToString("\n")
        },
        "calendar" to Command("[DAYS]", "what is coming (add TITLE WHEN: a new one)", "look in your calendar") { a, _ ->
            if (a.firstOrNull() == "add") {
                val at = `when`(a.getOrNull(2) ?: throw FriendlyException("phone calendar add \"TITLE\" \"2027-01-31 14:30\""))
                show(Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).putExtra(CalendarContract.Events.TITLE, a[1]).putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, at)); "Ready to save on the phone."
            } else {
                allowed("your calendar", Manifest.permission.READ_CALENDAR)
                val now = System.currentTimeMillis()
                val span = CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath("$now").appendPath("${now + (a.firstOrNull()?.toLongOrNull() ?: 7) * 86_400_000}").build()
                val f = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                rows(span, listOf("begin", "title", "eventLocation"), null, null, "begin").map { r -> r.split('\t', limit = 2).let { (b, rest) -> "${f.format(Date(b.toLong()))}\t$rest" } }.ifEmpty { listOf("Nothing is coming.") }.joinToString("\n")
            }
        },
        "where" to Command("", "where the phone is", "see where you are") { _, _ -> here().let { "${it.latitude} ${it.longitude} (within ${it.accuracy.toInt()} m)" } },
        "alarm" to Command("7:30 [WORDS]", "set one") { a, _ ->
            val (h, m) = need(a, "a time, such as 7:30").split(':').mapNotNull(String::toIntOrNull).takeIf { it.size == 2 } ?: throw FriendlyException("Write the time as 7:30 or 19:05.")
            show(Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, m).putExtra(AlarmClock.EXTRA_MESSAGE, a.drop(1).joinToString(" "))); "Ready in the clock."
        },
        "timer" to Command("SECONDS [WORDS]", "start one") { a, _ ->
            show(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, need(a, "how many seconds").toIntOrNull() ?: throw FriendlyException("Say how many seconds.")).putExtra(AlarmClock.EXTRA_MESSAGE, a.drop(1).joinToString(" "))); "Ready in the clock."
        },
        "torch" to Command("on|off", "the light") { a, _ ->
            val cm = app.getSystemService(CameraManager::class.java)
            val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true } ?: throw FriendlyException("This phone has no light.")
            cm.setTorchMode(id, need(a, "on or off") == "on"); ""
        },
        "vibrate" to Command("[MILLISECONDS]", "buzz") { a, _ -> @Suppress("DEPRECATION") app.getSystemService(Vibrator::class.java).vibrate(VibrationEffect.createOneShot((a.firstOrNull()?.toLongOrNull() ?: 400).coerceIn(1, 10_000), VibrationEffect.DEFAULT_AMPLITUDE)); "" },
        "volume" to Command("[0-100]", "of music and videos") { a, _ ->
            val am = app.getSystemService(AudioManager::class.java)
            val most = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            a.firstOrNull()?.toIntOrNull()?.let { am.setStreamVolume(AudioManager.STREAM_MUSIC, (it.coerceIn(0, 100) * most + 50) / 100, 0) }
            "${am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / most}"
        },
        "battery" to Command("", "how full, and whether it charges") { _, _ ->
            val b = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            fun n(k: String) = b?.getIntExtra(k, -1) ?: -1
            "${n(BatteryManager.EXTRA_LEVEL) * 100 / maxOf(1, n(BatteryManager.EXTRA_SCALE))}%${if (n(BatteryManager.EXTRA_PLUGGED) > 0) " charging" else ""} ${n(BatteryManager.EXTRA_TEMPERATURE) / 10.0}°C"
        },
        "info" to Command("", "the phone, its memory, storage and network") { _, _ ->
            val mem = ActivityManager.MemoryInfo().also { app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
            val disk = StatFs(Environment.getDataDirectory().path)
            val cm = app.getSystemService(ConnectivityManager::class.java)
            val net = cm.getNetworkCapabilities(cm.activeNetwork).let { c -> when { c == null -> "none"; c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"; c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"; else -> "other" } }
            fun gb(n: Long) = String.format(Locale.US, "%.1f GB", n / 1e9)
            val m = app.resources.displayMetrics
            "Phone\t${Build.MANUFACTURER} ${Build.MODEL}\nAndroid\t${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT}), ${Build.SUPPORTED_ABIS.first()}\nMemory\t${gb(mem.availMem)} free of ${gb(mem.totalMem)}\nStorage\t${gb(disk.availableBytes)} free of ${gb(disk.totalBytes)}\nNetwork\t$net\nScreen\t${m.widthPixels}x${m.heightPixels}"
        },
        "apps" to Command("[NAME]", "what is installed") { a, _ -> apps(a.joinToString(" ")).joinToString("\n") { (name, id) -> "$name\t$id" }.ifEmpty { "No app by that name." } },
        "launch" to Command("APP", "open an app by its name") { a, _ ->
            val (name, id) = apps(words(a, "an app’s name")).firstOrNull() ?: throw FriendlyException("There is no app called ${a.joinToString(" ")}. phone apps lists them.")
            show(app.packageManager.getLaunchIntentForPackage(id) ?: throw FriendlyException("$name can’t be opened.")); "Opened $name."
        },
        "settings" to Command("[wifi|bluetooth|…]", "open a settings page") { a, _ ->
            val page = a.firstOrNull()?.lowercase()
            show(Intent(PAGES[page] ?: page?.let { "android.settings.${it.uppercase()}_SETTINGS" } ?: Settings.ACTION_SETTINGS)); "Opened."
        },
        "files" to Command("", "open the phone’s own files here, in /sdcard") { _, _ ->
            if (!allFiles(app)) {
                if (Build.VERSION.SDK_INT >= 30) {
                    if (!answered()) throw FriendlyException("The phone’s files are still closed. To open them, run phone files and turn on access for Pervestiga on the page that opens.")
                } else allowed("the phone’s files", Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
            PhoneMachines.filesOpened(app)
            "The phone’s files are open, in /sdcard."
        },
        // The two halves of `phone control` that only the app can do (engine resources/linux/phone does the rest).
        "pairing" to Command("", "", "use the whole screen, in any app") { _, _ -> pairing() },
        "debug-port" to Command("", "") { _, _ -> found("_adb-tls-connect._tcp", 6_000)?.toString() ?: throw FriendlyException("Wireless debugging is off. Turn it on with: phone control") },
    )

    // ---------------------------------------------------------------- how

    private fun need(a: List<String>, what: String) = a.firstOrNull()?.takeIf { it.isNotBlank() } ?: throw FriendlyException("Say $what. phone help shows how.")
    private fun words(a: List<String>, what: String) = a.joinToString(" ").ifBlank { null } ?: throw FriendlyException("Say $what. phone help shows how.")
    private fun stamp() = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
    private fun clip() = app.getSystemService(ClipboardManager::class.java)
    private suspend fun <T> main(block: () -> T): T = withContext(Dispatchers.Main) { block() }
    private fun type(u: Uri) = app.contentResolver.getType(u) ?: "*/*"

    /** A file of the Linux as other apps may open it: a copy, so they see that one and nothing else. */
    private fun shared(f: File): Uri {
        if (!f.isFile) throw FriendlyException("There is no file ${f.name}.")
        val to = File(File(app.cacheDir, "shared/${counter.getAndIncrement()}").apply { mkdirs() }, f.name)
        f.copyTo(to, overwrite = true)
        return FileProvider.getUriForFile(app, "${app.packageName}.files", to)
    }

    /** A web page, over the app when that is what is on the screen. */
    private suspend fun page(link: Uri) = (link.scheme == "http" || link.scheme == "https") && inFront() && main { runCatching { PageOver.open(link, app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) }.getOrDefault(false) }

    /** Shows that page and waits for the answer: allowed, or come back from without it. */
    private suspend fun answered(): Boolean {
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
        if (!allFiles(app)) return false
        PhoneMachines.filesOpened(app)
        // A moment to see the switch go on, then back to what was waiting for it.
        delay(500); main { PageOver.back() }
        return true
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
        } catch (_: android.content.ActivityNotFoundException) { throw FriendlyException("No app on this phone can do that.") }
        catch (_: SecurityException) { throw FriendlyException("Android doesn’t let an app open that.") }
    }

    private fun builder(): NotificationCompat.Builder {
        val nm = app.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "From the terminal", NotificationManager.IMPORTANCE_HIGH))
        return NotificationCompat.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_notification).setPriority(NotificationCompat.PRIORITY_HIGH)
    }
    private fun post(text: String, open: PendingIntent? = null) {
        app.getSystemService(NotificationManager::class.java).notify("phone", counter.getAndIncrement(), builder().setContentTitle(text.lineSequence().first()).setContentText(text.substringAfter('\n', "")).setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build())
    }

    private suspend fun allowed(what: String, vararg permissions: String) {
        fun has() = permissions.any { ContextCompat.checkSelfPermission(app, it) == PackageManager.PERMISSION_GRANTED }
        if (!has() && !(PhoneActivity.ask(app, ::show) { putExtra("permissions", arrayOf(*permissions)) } && has())) throw FriendlyException("Pervestiga may not use $what. Allow it in the phone’s Settings, under Apps.")
    }

    private fun rows(uri: Uri, columns: List<String>, where: String?, args: Array<String>?, order: String): List<String> =
        app.contentResolver.query(uri, columns.toTypedArray(), where, args, order)?.use { c -> buildList { while (c.moveToNext() && size < 500) add(columns.indices.joinToString("\t") { c.getString(it).orEmpty() }.trimEnd()) } }.orEmpty()

    private fun `when`(s: String): Long = runCatching { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply { isLenient = false }.parse(s)!!.time }.getOrNull() ?: throw FriendlyException("Write when as 2027-01-31 14:30.")

    private fun apps(like: String): List<Pair<String, String>> {
        val pm = app.packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).map { it.loadLabel(pm).toString() to it.activityInfo.packageName }.distinct()
            .filter { (n, id) -> n.contains(like, true) || id.equals(like, true) }.sortedWith(compareBy({ !it.first.equals(like, true) }, { it.first.lowercase() }))
    }

    private suspend fun say(text: String) {
        val ready = CompletableDeferred<Boolean>()
        val tts = main { TextToSpeech(app) { ready.complete(it == TextToSpeech.SUCCESS) } }
        try {
            if (withTimeoutOrNull(10_000) { ready.await() } != true) throw FriendlyException("This phone has no voice installed.")
            for (part in text.chunked(TextToSpeech.getMaxSpeechInputLength() - 1)) tts.speak(part, TextToSpeech.QUEUE_ADD, null, "pv")
            delay(300)
            while (tts.isSpeaking) delay(200)
        } finally { tts.shutdown() }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private suspend fun here(): Location {
        allowed("where you are", Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val lm = app.getSystemService(LocationManager::class.java)
        val from = lm.getProviders(true).filter { it != LocationManager.PASSIVE_PROVIDER }
        if (from.isEmpty()) throw FriendlyException("Location is off. Turn it on with: phone settings location")
        from.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.filter { System.currentTimeMillis() - it.time < 120_000 }.minByOrNull { it.accuracy }?.let { return it }
        return withTimeoutOrNull(30_000) {
            suspendCancellableCoroutine { go ->
                val on = android.location.LocationListener { if (go.isActive) go.resume(it) }
                go.invokeOnCancellation { lm.removeUpdates(on) }
                for (p in from) runCatching { @Suppress("DEPRECATION") lm.requestSingleUpdate(p, on, android.os.Looper.getMainLooper()) }
            }
        } ?: from.firstNotNullOfOrNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() } ?: throw FriendlyException("The phone couldn’t find where it is.")
    }

    // ---------------------------------------------------------------- the whole screen, by wireless debugging

    /**
     * Android's own way to let a program use the whole phone: the user turns on wireless debugging and pairs it with
     * a code only they see. The page that shows the code closes when it is left, so the code is typed in a notification.
     */
    private suspend fun pairing(): String {
        if (Build.VERSION.SDK_INT < 30) throw FriendlyException("This needs Android 11 or later.")
        if (Settings.Global.getInt(app.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 0) {
            show(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
            throw FriendlyException("First turn on Developer options: on the page that opened, tap Build number seven times (it may be under Software information). Then run phone control again.")
        }
        if (Build.VERSION.SDK_INT >= 33) allowed("notifications", Manifest.permission.POST_NOTIFICATIONS)
        val action = "${app.packageName}.PAIR"
        val typed = CompletableDeferred<String>()
        val got = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { RemoteInput.getResultsFromIntent(i)?.getCharSequence("code")?.toString()?.filter(Char::isDigit)?.let { if (it.length == 6) typed.complete(it) else ask(action, "The code has six digits. Type it here") } }
        }
        ContextCompat.registerReceiver(app, got, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            ask(action, "Type the pairing code here")
            show(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).putExtra(":settings:fragment_args_key", "toggle_adb_wireless"))
            var port: Int? = null
            val code = withTimeoutOrNull(300_000) {
                // The port is there only while the page with the code is open.
                while (port == null) port = found("_adb-tls-pairing._tcp", 5_000)
                typed.await()
            } ?: throw FriendlyException("No pairing code came. Run phone control again when you are ready.")
            return "$port $code"
        } finally {
            app.unregisterReceiver(got)
            app.getSystemService(NotificationManager::class.java).cancel("phone", PAIRING)
        }
    }
    private fun ask(action: String, words: String) {
        val reply = PendingIntent.getBroadcast(app, 0, Intent(action).setPackage(app.packageName), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        app.getSystemService(NotificationManager::class.java).notify("phone", PAIRING, builder().setContentTitle(words).setOngoing(true)
            .setStyle(NotificationCompat.BigTextStyle().bigText("In Developer options, open Wireless debugging and turn it on. Tap “Pair device with pairing code”, pull this notification down, and type the six digits. Pervestiga’s terminal and Assistant can then use the whole phone, until you turn wireless debugging off."))
            .addAction(NotificationCompat.Action.Builder(0, "Enter the code", reply).addRemoteInput(RemoteInput.Builder("code").setLabel("Six digits").build()).build()).build())
    }

    /** The port this phone itself offers under a name, on its own network; null when it doesn't. */
    private suspend fun found(service: String, waitMs: Long): Int? {
        val nsd = app.getSystemService(NsdManager::class.java)
        val port = CompletableDeferred<Int>()
        val mine by lazy { runCatching { java.net.NetworkInterface.getNetworkInterfaces().asSequence().flatMap { it.inetAddresses.asSequence() }.map { it.hostAddress }.toSet() }.getOrDefault(emptySet()) }
        val on = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(s: NsdServiceInfo) {
                @Suppress("DEPRECATION") nsd.resolveService(s, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(s: NsdServiceInfo, e: Int) {}
                    @Suppress("DEPRECATION") override fun onServiceResolved(s: NsdServiceInfo) { if (s.host?.hostAddress in mine) port.complete(s.port) }
                })
            }
            override fun onServiceLost(s: NsdServiceInfo) {}
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) {}
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
        }
        nsd.discoverServices(service, NsdManager.PROTOCOL_DNS_SD, on)
        try { return withTimeoutOrNull(waitMs) { port.await() } } finally { runCatching { nsd.stopServiceDiscovery(on) } }
    }

    companion object {
        private const val CHANNEL = "terminal"
        private const val PAIRING = 7
        private val counter = AtomicInteger(100)
        private val PAGES = mapOf("wifi" to Settings.ACTION_WIFI_SETTINGS, "bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS, "location" to Settings.ACTION_LOCATION_SOURCE_SETTINGS, "battery" to Intent.ACTION_POWER_USAGE_SUMMARY, "storage" to Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
            "developer" to Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, "apps" to Settings.ACTION_APPLICATION_SETTINGS, "data" to Settings.ACTION_DATA_ROAMING_SETTINGS, "date" to Settings.ACTION_DATE_SETTINGS, "sound" to Settings.ACTION_SOUND_SETTINGS, "display" to Settings.ACTION_DISPLAY_SETTINGS)

        private val asking = kotlinx.coroutines.sync.Mutex()

        /** Android asks the user for the phone's files: [needed] for something going on, which waits for the answer, or just once, when they first use the terminal. */
        suspend fun askFiles(app: Context, needed: Boolean) {
            val prefs = app.getSharedPreferences("pervestiga", Context.MODE_PRIVATE)
            if (allFiles(app) || (!needed && prefs.getBoolean("asked_files", false))) return
            prefs.edit().putBoolean("asked_files", true).apply()
            val go: suspend () -> Unit = { try { PhoneActions(app).run(listOf("files"), true) { File(it) } } catch (_: FriendlyException) {} }
            // Several at once are one question.
            if (needed) asking.withLock { if (!allFiles(app)) go() }
            else if (asking.tryLock()) Backend.scope.launch(Dispatchers.IO) { try { go() } finally { asking.unlock() } }
        }

        /** Whether the user has let the app see all the phone's files (`phone files`). */
        fun allFiles(app: Context) = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else ContextCompat.checkSelfPermission(app, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }
}
