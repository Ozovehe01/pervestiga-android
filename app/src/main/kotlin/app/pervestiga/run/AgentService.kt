package app.pervestiga.run

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.pervestiga.MainActivity
import app.pervestiga.core.clipRequest
import app.pervestiga.data.InviteAlerts
import app.pervestiga.data.OpenedNote
import app.pervestiga.ui.AgentSessions
import app.pervestiga.ui.AgentWork
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the app awake while the Assistant works, so it goes on with another app open or the phone
 * locked. Its notification says what it's doing, opens the note, and has Stop. It does no work of its
 * own (AgentSessions does), and ends as soon as nothing is being worked on.
 */
class AgentService : Service() {
    private val scope = MainScope()
    private var watching: Job? = null
    private var lastStart = 0
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        // First, whatever this start is for: Android ends an app that starts this and doesn't show it.
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        runCatching { ServiceCompat.startForeground(this, ID, working(AgentSessions.working.value), type) }
        if (intent?.action == STOP) intent.getStringExtra(NOTE)?.let(AgentSessions::stop)
        if (awake == null) awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pervestiga:assistant").apply {
            setReferenceCounted(false)
            acquire(MAX_AWAKE_MS)
        }
        if (watching == null) watching = scope.launch {
            AgentSessions.working.collect { works ->
                if (works.isEmpty()) stopSelf(lastStart) // a start on its way keeps it (stopSelf knows a later one)
                else if (InviteAlerts.allowed(this@AgentService)) NotificationManagerCompat.from(this@AgentService).notifySafely(ID, working(works))
            }
        } else if (AgentSessions.working.value.isEmpty()) stopSelf(lastStart)
        return START_NOT_STICKY // after the app is killed, the request is picked up when its note is opened (KeptRuns)
    }

    /** Android 15 allows six hours a day of this: past it, the work goes on for as long as the phone lets it. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        awake?.let { if (it.isHeld) it.release() }
        awake = null
        super.onDestroy()
    }

    private fun working(works: List<AgentWork>): Notification {
        channels(this)
        val w = works.lastOrNull()
        return NotificationCompat.Builder(this, WORKING)
            .setSmallIcon(app.pervestiga.R.drawable.ic_notification)
            .setContentTitle(w?.let { clipRequest(it.request) } ?: "The Assistant is working")
            .setContentText(w?.doing.orEmpty())
            .setSubText(if (works.size > 1) "${works.size} notes" else null)
            .setProgress(0, 0, true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .apply {
                if (w != null) {
                    setContentIntent(opens(this@AgentService, w.noteId))
                    addAction(0, "Stop", PendingIntent.getService(
                        this@AgentService, w.noteId.hashCode(),
                        Intent(this@AgentService, AgentService::class.java).setAction(STOP).putExtra(NOTE, w.noteId),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ))
                }
            }
            .build()
    }

    companion object {
        private const val WORKING = "assistant"
        private const val DONE = "assistant-done"
        private const val DONE_TAG = "assistant-done"
        private const val ID = 71
        private const val STOP = "app.pervestiga.STOP_ASSISTANT"
        private const val NOTE = "note"
        private const val MAX_AWAKE_MS = 6 * 3_600_000L

        /** Started as a request begins, with the app in front (Android refuses it from the background: the work goes on without it then). */
        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, AgentService::class.java)) }
                .onFailure { android.util.Log.w("Pervestiga", "the Assistant's notification couldn't start", it) }
        }

        /** The request ended with its note not on the screen: how, and a tap opens the note. */
        fun tellDone(context: Context, noteId: String, title: String, text: String) {
            if (!InviteAlerts.allowed(context)) return
            channels(context)
            val n = NotificationCompat.Builder(context, DONE)
                .setSmallIcon(app.pervestiga.R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(opens(context, noteId))
                .setAutoCancel(true)
                .build()
            NotificationManagerCompat.from(context).notifySafely(noteId.hashCode(), n, DONE_TAG)
        }

        fun clearDone(context: Context, noteId: String) = NotificationManagerCompat.from(context).cancel(DONE_TAG, noteId.hashCode())

        private fun opens(context: Context, noteId: String): PendingIntent = PendingIntent.getActivity(
            context, noteId.hashCode(), OpenedNote.intent(context, MainActivity::class.java, noteId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        /** Notifications can be turned off between the check and this: then there is nothing to show. */
        private fun NotificationManagerCompat.notifySafely(id: Int, n: Notification, tag: String? = null) {
            try { notify(tag, id, n) } catch (_: SecurityException) {}
        }

        private fun channels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(WORKING) == null) nm.createNotificationChannel(NotificationChannel(WORKING, "Assistant working", NotificationManager.IMPORTANCE_LOW).apply {
                description = "What the Assistant is doing, while it works"
                setShowBadge(false)
            })
            if (nm.getNotificationChannel(DONE) == null) nm.createNotificationChannel(NotificationChannel(DONE, "Assistant finished", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "When the Assistant finishes with its note closed"
            })
        }
    }
}
