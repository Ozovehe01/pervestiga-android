package app.pervestiga.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.pervestiga.data.Accounts
import app.pervestiga.data.Connections
import app.pervestiga.data.SignIn
import app.pervestiga.data.CloudLab
import kotlinx.coroutines.launch

/** Models: those in the user's lab, and every public one on Hugging Face (ui's ModelsList). */
@Composable
fun ModelsScreen(onHome: () -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val signedIn = LocalSignedIn.current
    ModelsList(signedIn, CloudLab, { e, action -> Accounts.message(e, action) }, { scope.launch { Connections.start(context, Connections.Provider.Hf) } }) { again ->
        TopBar(onHome = onHome) {
            if (again != null) TextBtn("Refresh", again)
            AccountButton(onSettings)
        }
        Text("Models", Modifier.padding(top = 8.dp), style = Type.h1, color = t.fg)
        Muted("The models in your lab, and every public one on Hugging Face.", Modifier.padding(top = 8.dp))
        if (!signedIn) NeedsAccount(SignIn.MODELS, "The lab is in the cloud, where models are trained, kept and tried.", Modifier.padding(top = 28.dp))
    }
}
