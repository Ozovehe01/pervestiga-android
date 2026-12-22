package app.pervestiga.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import app.pervestiga.run.SpendQuestions

/** Asked before a run on the user's own account: what it costs, in the server's words. Anything but "Run it" is a no. */
@Composable
fun SpendDialog() {
    val q = SpendQuestions.current ?: return
    AlertDialog(
        onDismissRequest = { SpendQuestions.answer(q, false) },
        containerColor = t.bg,
        title = { Text("Run on your account?", style = Type.xl, color = t.fg) },
        text = { Text(q.text, style = Type.sm, color = t.muted) },
        confirmButton = { TextBtn("Run it", { SpendQuestions.answer(q, true) }, strong = true) },
        dismissButton = { TextBtn("Cancel", { SpendQuestions.answer(q, false) }) },
    )
}
