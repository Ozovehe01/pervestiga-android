package app.pervestiga.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

/** The web's window.prompt: a one-field dialog in the app's own look. */
@Composable
fun PromptDialog(title: String, initial: String, onDone: (String?) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        containerColor = t.bg,
        shape = Cut2xl,
        title = { Text(title, style = Type.body, color = t.fg) },
        text = { UnderlineField(value, { value = it }, title, Modifier.focusRequester(focus), KeyboardOptions(imeAction = ImeAction.Done), KeyboardActions { onDone(value) }) },
        confirmButton = { TextBtn("OK", { onDone(value) }, strong = true) },
        dismissButton = { TextBtn("Cancel", { onDone(null) }) },
    )
}

/** The web's window.confirm, in the app's own look. */
@Composable
fun ConfirmDialog(message: String, title: String? = null, confirmLabel: String = "OK", onDone: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onDone(false) },
        containerColor = t.bg,
        shape = Cut2xl,
        title = title?.let { { Text(it, style = Type.xl, color = t.fg) } },
        text = { Text(message, style = if (title != null) Type.sm else Type.body, color = if (title != null) t.muted else t.fg) },
        confirmButton = { TextBtn(confirmLabel, { onDone(true) }, strong = true) },
        dismissButton = { TextBtn("Cancel", { onDone(false) }) },
    )
}

/** A failure in place (Notice.kt), with its next step when there is one; nothing when [text] is null. */
@Composable
fun ErrorLine(text: String?, modifier: Modifier = Modifier, actions: List<NoticeAction> = emptyList(), onDismiss: (() -> Unit)? = null) {
    if (text != null) Notice(text, modifier.padding(vertical = 8.dp), actions, onDismiss)
}
