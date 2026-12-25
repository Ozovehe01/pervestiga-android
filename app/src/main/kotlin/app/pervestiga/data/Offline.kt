package app.pervestiga.data

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.LocalData
import app.pervestiga.core.Op
import app.pervestiga.core.PHONE_OWNER
import app.pervestiga.core.accountOnly
import app.pervestiga.core.apply
import app.pervestiga.core.isTransient
import app.pervestiga.core.phoneOnly
import app.pervestiga.core.sent
import app.pervestiga.core.staying
import app.pervestiga.core.toPhone
import app.pervestiga.core.withPhone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant

/**
 * Where the notes are: on this phone (core Offline.kt is the pure part). Notes, code cells and projects
 * live in a database here (OfflineStore: a row per note and per cell, so a change writes only what it
 * touched, however much there is). Nothing leaves the phone by itself. A note its owner chose to sync is
 * in their account too: a change to it is made here first and queued, and the queue is sent in order
 * whenever there is a connection (at once after a change, when the network comes back, and when the app
 * starts); what changed in the account comes the other way once the queue is empty. So opening, editing,
 * running and saving never wait on the network or need an account.
 */
object Offline {
    private val lock = Mutex()
    private val sending = Mutex()
    private val syncing = Mutex()
    private var dir: File? = null
    private var store: OfflineStore? = null
    private var prefs: SharedPreferences? = null
    /** Whose copy is open: an account, or [PHONE_OWNER] with none. */
    @Volatile private var owner: String? = null
    /** Who last signed in here and didn't sign out: their notes stay open though the login has run out. */
    val remembered: String? get() = prefs?.getString(OWNER, null)
    private val _data = MutableStateFlow(LocalData())
    val data: StateFlow<LocalData> = _data.asStateFlow()

    /** Changes made on the phone and not yet on the server (the save status shows them). */
    private val _waiting = MutableStateFlow(0)
    val waiting: StateFlow<Int> = _waiting.asStateFlow()

    /** Whether the phone has a connection now (the system's own view, kept current). */
    @Volatile var online = true
        private set

    /** What became of notes that couldn't join the account, by note, for their screens to say. */
    private val _refused = MutableStateFlow<Map<String, String>>(emptyMap())
    val refused: StateFlow<Map<String, String>> = _refused.asStateFlow()

    fun init(context: Context) {
        prefs = context.getSharedPreferences("offline", Context.MODE_PRIVATE)
        dir = File(context.filesDir, "offline").apply { mkdirs() }
        store = OfflineStore(context)
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        online = cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { online = true; Backend.scope.launch { runCatching { syncAccount() } } }
                override fun onLost(network: Network) { online = false }
            })
        }
    }

    private fun now() = Instant.now().toString()

    /** Opens the copy of whoever is signed in, or this phone's own (once per account). */
    private suspend fun ensure() {
        val uid = Backend.owner()
        if (owner == uid) return
        lock.withLock { if (owner != uid) open(uid) }
    }

    private fun load(uid: String): LocalData? = store?.load(uid) ?: run {
        // A copy kept before the database (one file for the whole account) moves over once.
        val f = dir?.let { File(it, "$uid.json") }?.takeIf { it.isFile } ?: return null
        val old = runCatching { Backend.json.decodeFromString(LocalData.serializer(), f.readText()) }.getOrNull() ?: return null
        store?.save(uid, LocalData(), old)
        f.delete()
        old
    }

    /** Opens [uid]'s copy. What is on this phone alone stays, whoever signs in: it goes along from the copy that was open. */
    private suspend fun open(uid: String) {
        val next = withContext(Dispatchers.IO) {
            var next = load(uid) ?: LocalData()
            for (was in listOfNotNull(owner, remembered, PHONE_OWNER).distinct()) {
                if (was == uid) continue
                val there = load(was) ?: continue
                val stays = if (was == PHONE_OWNER) there else there.staying(now()).also { NoteFolder.remember(was, there) }
                val with = next.withPhone(stays.phoneOnly())
                // Here first, then gone there: stopped half-way, the notes are in both and come along again.
                store?.save(uid, next, with)
                next = with
                leaveBehind(was, there, stays)
            }
            next
        }
        prefs?.edit()?.apply { if (uid == PHONE_OWNER) remove(OWNER) else putString(OWNER, uid) }?.commit()
        _data.value = next
        _waiting.value = next.outbox.size
        owner = uid
    }

    /** An account's copy when its notes are the phone's own now ([stays]): kept only while something in it still waits to be sent. */
    private fun leaveBehind(uid: String, there: LocalData, stays: LocalData) {
        if (uid == PHONE_OWNER || stays.outbox.isEmpty()) store?.drop(uid) else store?.save(uid, there, stays.accountOnly())
    }

    /** Keeps what changed between two versions of the copy (one transaction: all of it or none). */
    private suspend fun save(before: LocalData, after: LocalData) {
        val uid = owner ?: return
        withContext(Dispatchers.IO) { store?.save(uid, before, after) }
    }

    /**
     * Signed out: every note stays on this phone, and joins the account again when it is signed in to.
     * [drawn]: what their runs made, in files of this phone's own. [gone]: the account is no more, and its notes with it.
     */
    suspend fun signedOut(gone: Boolean = false, drawn: Map<String, app.pervestiga.core.LastRun> = emptyMap()) {
        lock.withLock {
            val uid = owner ?: remembered ?: return
            if (uid == PHONE_OWNER) return
            val next = withContext(Dispatchers.IO) {
                val there = if (owner == uid) _data.value else load(uid) ?: LocalData()
                val stays = if (gone) LocalData() else there.staying(now()).withRuns(drawn).also { NoteFolder.remember(uid, there) }
                val mine = (if (gone) there else stays).phoneOnly().let { if (gone) it.copy(apart = emptyMap()) else it }
                store?.save(PHONE_OWNER, LocalData(), mine)
                leaveBehind(uid, there, stays)
                mine
            }
            prefs?.edit()?.remove(OWNER)?.commit()
            _data.value = next
            _waiting.value = 0
            owner = PHONE_OWNER
        }
        Backend.changed()
    }

    /** The cells with these runs, those that haven't run again since. */
    fun LocalData.withRuns(runs: Map<String, app.pervestiga.core.LastRun>) =
        copy(cells = cells + runs.mapNotNull { (cell, run) -> cells[cell]?.takeIf { it.lastRun?.ranAt == run.ranAt }?.let { cell to it.copy(lastRun = run) } })

    /** The phone's copy as it is now. */
    suspend fun read(): LocalData { ensure(); return _data.value }

    /** Replaces the copy with [f] of it (what the server sent back, say). */
    suspend fun update(f: (LocalData) -> LocalData) = replace(false, f)
    /** The same, with what was written on other devices. */
    suspend fun fromAccount(f: (LocalData) -> LocalData) = replace(true, f)

    private suspend fun replace(fromAccount: Boolean, f: (LocalData) -> LocalData) {
        ensure()
        lock.withLock {
            val before = _data.value
            val next = f(before)
            if (next === before) return
            _data.value = next
            _waiting.value = next.outbox.size
            save(before, next)
            if (fromAccount) app.pervestiga.run.AutoRuns.elsewhere(next.cells.values.filter { it.content != before.cells[it.id]?.content }.mapTo(HashSet()) { it.noteId })
        }
    }

    /** A change: made here now. In a note that syncs it is queued too, and sent as soon as there is a connection. */
    suspend fun change(op: Op, notify: Boolean = true) {
        // With no account nothing waits for one: not even a run's result for a cell deleted meanwhile.
        update { d -> d.apply(op, now(), here = !d.all).let { if (owner == PHONE_OWNER && it.outbox.isNotEmpty()) it.copy(outbox = emptyList()) else it } }
        if (notify) Backend.changed()
        kick()
    }

    /** Sends the queue in the background. */
    fun kick() { Backend.scope.launch { runCatching { send() } } }

    /**
     * Sends the queue in order, each change once it is on the server. "Not now" (no connection, the
     * server busy) stops and keeps the rest for the next time; a change the server refuses for good
     * (a note deleted elsewhere) is dropped. True when nothing is left to send.
     */
    suspend fun send(): Boolean {
        ensure()
        if (!online || !Backend.signedIn()) return _data.value.outbox.isEmpty()
        sending.withLock {
            while (true) {
                val op = _data.value.outbox.firstOrNull() ?: break
                try {
                    Backend.sendOp(op)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (isTransient(Accounts.facts(e))) return false
                    android.util.Log.w("Pervestiga", "a queued change was refused and dropped: ${op::class.simpleName}", e)
                    // A note that can't join the account is never lost for it: it stays on this phone, and says why.
                    val ids = when (op) { is Op.CreateNote -> listOf(op.note.id); is Op.CreateCells -> op.rows.map { it.noteId }.distinct(); is Op.JoinNote -> listOf(op.id); else -> emptyList() }
                    if (ids.isNotEmpty()) {
                        val why = (e as? FriendlyException)?.message ?: "This note couldn’t be saved to the cloud. It is still on this phone."
                        update { ids.fold(it) { d, id -> d.toPhone(id, false, now()).copy(all = d.all) }.sent(op) }
                        _refused.value += ids.associateWith { why }
                        Backend.changed()
                        continue
                    }
                }
                update { it.sent(op) }
            }
        }
        return true
    }

    @Volatile private var lastSync = 0L

    /**
     * Brings the copy up to date with the server once the queue is sent (only what changed, once
     * the copy is complete: Backend.syncCopy); what's shown is read again when anything changed.
     * Quiet on failure.
     */
    suspend fun syncAccount() {
        if (!online || !Backend.signedIn() || syncing.isLocked) return
        syncing.withLock {
            lastSync = System.currentTimeMillis()
            NoteFolder.rejoin()
            if (!send()) return
            runCatching { PendingOutputs.uploadAll(); OutputStore.uploadMade() }.onFailure {
                if (it is CancellationException) throw it
                return // what runs drew is on its way first: the account's cells have none of it yet
            }
            if (!send()) return
            runCatching { if (Backend.syncCopy()) Backend.changed() }.onFailure {
                if (it is CancellationException) throw it
                android.util.Log.w("Pervestiga", "couldn't bring the copy up to date", it)
            }
        }
    }

    /** A sync unless one ran in the last [gapMs] (when the app comes back, on a timer, after a read). */
    fun syncSoon(gapMs: Long = 30_000) {
        if (Backend.signedIn() && System.currentTimeMillis() - lastSync >= gapMs) Backend.scope.launch { runCatching { syncAccount() } }
    }

    /** Why a note isn't in the account was read. */
    fun heard(noteId: String) { _refused.value -= noteId }

    private const val OWNER = "owner"
}
