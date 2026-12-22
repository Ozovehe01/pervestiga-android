package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.pervestiga.data.Accounts
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// The Undo message (the web's lib/ui/undo.ts and UndoToast): after deleting a note, one short message
// with Undo for a few seconds, wherever the user lands. One at a time: a newer one replaces it.

/** How long the message stays, in seconds (the web's UNDO_SECONDS). */
const val UNDO_SECONDS = 8

class UndoOffer(val id: Long, val message: String, val undo: suspend () -> Unit)

object UndoOffers {
    var current by mutableStateOf<UndoOffer?>(null)
        private set
    private var nextId = 1L

    /** Shows the message with Undo; returns its id. */
    fun offer(message: String, undo: suspend () -> Unit): Long {
        val o = UndoOffer(nextId++, message, undo)
        current = o
        return o.id
    }

    /** Hides the message, if it is still this one (a newer message stays). */
    fun dismiss(id: Long) {
        if (current?.id == id) current = null
    }
}

/** The message, Undo and Close, above the tab bar. It goes after a few seconds, or once Undo has worked. */
@Composable
fun UndoBar(modifier: Modifier = Modifier) {
    val offer = UndoOffers.current ?: return
    val scope = rememberCoroutineScope()
    var busy by remember(offer.id) { mutableStateOf(false) }
    var error by remember(offer.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(offer.id) {
        delay(UNDO_SECONDS * 1000L)
        UndoOffers.dismiss(offer.id)
    }
    val shape = CutXl
    PageColumn(modifier.padding(vertical = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().clip(shape).background(t.raise).border(1.dp, t.line, shape).padding(start = 16.dp, end = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(error ?: offer.message, Modifier.weight(1f), style = Type.sm, color = t.fg)
            TextBtn(if (busy) "Restoring…" else "Undo", {
                if (busy) return@TextBtn
                busy = true
                error = null
                scope.launch {
                    try {
                        offer.undo()
                        UndoOffers.dismiss(offer.id)
                    } catch (e: Exception) {
                        error = Accounts.message(e, "restore")
                        busy = false
                    }
                }
            }, strong = true, enabled = !busy)
            TextBtn("Close", { UndoOffers.dismiss(offer.id) }, color = t.muted)
        }
    }
}
