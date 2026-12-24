package app.pervestiga.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

// How the app says something went wrong, in place: a line down the left edge, as a cell's says how it went,
// the message in plain words (core UserMessage), and the next step as text buttons (Try again, Dismiss).
// Errors are announced at once, information politely. Also: whether the phone is online, and the bar that
// says so when it isn't.

/** A next step under a notice. */
data class NoticeAction(val label: String, val onClick: () -> Unit)

@Composable
fun Notice(text: String, modifier: Modifier = Modifier, actions: List<NoticeAction> = emptyList(), onDismiss: (() -> Unit)? = null, error: Boolean = true) {
    val edge = if (error) t.fail else t.faint
    Row(
        modifier.fillMaxWidth()
            .drawBehind { val w = 3.dp.toPx(); drawLine(edge, Offset(w / 2, 0f), Offset(w / 2, size.height), w) }
            .padding(start = 16.dp, top = 4.dp, bottom = if (actions.isEmpty() && onDismiss == null) 4.dp else 0.dp)
            .semantics(mergeDescendants = false) { liveRegion = if (error) LiveRegionMode.Assertive else LiveRegionMode.Polite },
    ) {
        Column(Modifier.weight(1f)) {
            Text(text, style = Type.sm, color = t.fg)
            if (actions.isNotEmpty() || onDismiss != null) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                actions.forEach { TextBtn(it.label, it.onClick, strong = true) }
                if (onDismiss != null) TextBtn("Dismiss", onDismiss)
            }
        }
    }
}

/** Whether the phone has a working connection now, kept current. [onBack] runs each time it comes back. */
@Composable
fun rememberOnline(onBack: () -> Unit = {}): Boolean {
    val context = LocalContext.current
    var online by remember { mutableStateOf(isOnline(context)) }
    val back by androidx.compose.runtime.rememberUpdatedState(onBack)
    DisposableEffect(context) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { main.post { if (!online) { online = true; back() } } }
            override fun onLost(network: Network) { main.post { online = isOnline(context) } }
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) }
        onDispose { runCatching { cm.unregisterNetworkCallback(cb) } }
    }
    return online
}

private fun isOnline(context: Context): Boolean {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}

/** A slim bar while offline: what still works and what waits. */
@Composable
fun OfflineBar(online: Boolean, modifier: Modifier = Modifier) {
    if (online) return
    Row(
        modifier.fillMaxWidth().background(t.tint).heightIn(min = 36.dp).padding(horizontal = 20.dp, vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(6.dp).background(t.fail, Stud))
        Text("You’re offline. Your notes and Python still work, and sync when you’re back.", style = Type.xs, color = t.fg)
    }
}
