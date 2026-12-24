package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.pervestiga.BuildConfig
import app.pervestiga.core.USERNAME_HINT
import app.pervestiga.core.isValidEmail
import app.pervestiga.core.isValidUsername
import app.pervestiga.core.looksLikeEmail
import app.pervestiga.core.normalizeUsername
import app.pervestiga.data.Accounts
import kotlinx.coroutines.launch

// Signed-out screens, as the web's login/page.tsx and components/choose-username.tsx. Same words,
// same order. The app opens straight on sign in; the web's marketing landing stays on the web.

private const val UNCONFIRMED = "Confirm your email first. Open the link we sent you."
private const val WRONG = "Wrong email, username or password."

@Composable
fun LoginScreen(startInSignUp: Boolean) {
    val uri = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var signin by rememberSaveable { mutableStateOf(!startInSignUp) }
    var identifier by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var sent by rememberSaveable { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }

    fun fail(message: String) { loading = false; error = message }

    fun submit() {
        error = null
        sent = null
        if (pass.length < 8) return run { error = "Password needs at least 8 characters." }
        loading = true
        scope.launch {
            try {
                if (signin) {
                    val id = identifier.trim()
                    val address = if (looksLikeEmail(id)) id else Accounts.emailForUsername(normalizeUsername(id), pass) ?: return@launch fail(WRONG)
                    when (val r = Accounts.signIn(address, pass)) {
                        Accounts.SignIn.Ok -> Unit // the session change takes the app in
                        Accounts.SignIn.Unconfirmed -> fail(UNCONFIRMED)
                        Accounts.SignIn.Wrong -> fail(WRONG)
                        is Accounts.SignIn.Failed -> fail(r.message)
                    }
                } else {
                    val name = normalizeUsername(username)
                    if (!isValidUsername(name)) return@launch fail("Username: $USERNAME_HINT")
                    val em = identifier.trim()
                    if (!isValidEmail(em)) return@launch fail("Enter a valid email.")
                    if (!Accounts.usernameAvailable(name)) return@launch fail("That username is taken.")
                    if (Accounts.signUp(em, pass, name)) {
                        loading = false
                        signin = true
                        sent = em
                    }
                }
            } catch (e: Exception) {
                fail(Accounts.message(e, if (signin) "sign_in" else "sign_up"))
            }
        }
    }

    fun resend() {
        val em = identifier.trim()
        if (!isValidEmail(em)) return run { error = "Enter your email to resend the link." }
        loading = true
        scope.launch {
            try {
                Accounts.resend(em)
                loading = false
                error = null
                sent = em
            } catch (e: Exception) {
                fail(Accounts.message(e, "resend"))
            }
        }
    }

    val canResend = sent != null || error == UNCONFIRMED
    val noCaps = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false)

    // The front page's metal, above what is filled in. Its size is the screen's, so the keyboard moves nothing.
    val screen = LocalConfiguration.current
    val wide = screen.screenWidthDp.toFloat()
    val room = (screen.screenHeightDp - 560f).coerceIn(56f, 220f)
    val scroll = rememberScrollState()
    Box(Modifier.fillMaxSize()) {
        val radius = room / 2 + 12
        val right = (wide + minOf(wide, 440f)) / 2 - 20
        Metal((right - radius).dp, (52 + radius).dp, radius.dp, Modifier.fillMaxWidth().height((64 + 2 * radius).dp).offset { IntOffset(0, -scroll.value) }, motionAllowed())
        PageColumn(Modifier.fillMaxHeight().verticalScroll(scroll).padding(bottom = 24.dp), maxWidth = 440.dp) {
            Row(Modifier.height(64.dp), verticalAlignment = Alignment.CenterVertically) { Logo() }
            Gap((room + 32).dp)
            Text(if (signin) "Sign in" else "Create account", Modifier.padding(bottom = 24.dp), style = Type.h1.copy(fontSize = minOf(38f, wide * 0.095f).sp), color = t.fg)
            val deleted by Accounts.deletedNotice.collectAsState()
            if (deleted) {
                Notice("Your account and everything in it were deleted.", Modifier.padding(bottom = 16.dp), onDismiss = { Accounts.clearDeletedNotice() }, error = false)
            }
            GoogleButton(enabled = !loading, onError = { error = it })
            Text("or", Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 8.dp), style = Type.xs.copy(textAlign = TextAlign.Center), color = t.faint)
            if (!signin) UnderlineField(username, { username = it }, "Username", keyboard = noCaps)
            UnderlineField(
                identifier, { identifier = it }, if (signin) "Email or username" else "Email",
                keyboard = noCaps.copy(keyboardType = KeyboardType.Email),
            )
            UnderlineField(pass, { pass = it }, if (signin) "Password" else "Password (8+ characters)", password = true,
                keyboard = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
            error?.let { Notice(it, Modifier.padding(top = 16.dp), onDismiss = { error = null }) }
            sent?.let {
                Notice("We sent a link to $it. Open it to confirm, then you're in. Check spam if it's not there.", Modifier.padding(top = 16.dp), error = false)
            }
            Gap(32.dp)
            FilledBtn(if (signin) "Sign in" else "Create account", ::submit, Modifier.fillMaxWidth(), enabled = !loading)
            TextBtn(
                if (signin) "Create an account" else "I have an account",
                { signin = !signin; error = null }, Modifier.fillMaxWidth().padding(top = 4.dp), center = true,
            )
            if (signin && canResend) TextBtn("Resend confirmation email", ::resend, Modifier.fillMaxWidth(), enabled = !loading, center = true)
            if (!signin) Text("Free, with no card. Your notes stay on this phone, with a private copy in your account.", Modifier.fillMaxWidth().padding(top = 8.dp), style = Type.xs, color = t.faint, textAlign = TextAlign.Center)
            Row(Modifier.fillMaxWidth().padding(top = 40.dp), horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally)) {
                TextBtn("Privacy", { uri.openUri(BuildConfig.WEB_URL + "/privacy") }, style = Type.xs)
                TextBtn("Terms", { uri.openUri(BuildConfig.WEB_URL + "/terms") }, style = Type.xs)
            }
        }
    }
}

/**
 * Continue with Google, drawn as the Sign in with Google button the web renders
 * (filled black in dark mode, outlined in light, Google's G). The session change
 * takes the app in; a new account goes to the username picker first.
 */
@Composable
private fun GoogleButton(enabled: Boolean, onError: (String) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val dark = t.dark
    val shape = CutSm
    Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
        Row(
            Modifier.fillMaxWidth().widthIn(max = 400.dp).height(40.dp)
                .background(if (dark) Color(0xFF131314) else Color.White, shape).border(1.dp, if (dark) Color(0xFF8E918F) else Color(0xFF747775), shape)
                .plainClick(enabled = enabled && !busy) {
                    busy = true
                    scope.launch {
                        when (val r = app.pervestiga.data.GoogleSignIn.signIn(context)) {
                            is app.pervestiga.data.GoogleSignIn.Result.Failed -> onError(r.message)
                            else -> Unit
                        }
                        busy = false
                    }
                }
                .semantics(mergeDescendants = true) { contentDescription = "Continue with Google" },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(app.pervestiga.R.drawable.ic_google_g), contentDescription = null, Modifier.size(18.dp))
            Text(
                "Continue with Google", Modifier.padding(start = 10.dp),
                style = TextStyle(fontFamily = Type.sans, fontSize = 14.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.25.sp),
                color = if (dark) Color(0xFFE3E3E3) else Color(0xFF1F1F1F),
            )
        }
    }
}

@Composable
fun WelcomeScreen(suggestion: String, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf(suggestion) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    fun save() {
        val wanted = normalizeUsername(name)
        if (!isValidUsername(wanted)) return run { error = USERNAME_HINT }
        saving = true
        error = null
        scope.launch {
            try {
                Accounts.setUsername(wanted)
                onDone()
            } catch (e: Exception) {
                error = Accounts.message(e, "username")
            } finally {
                saving = false
            }
        }
    }

    PageColumn(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), maxWidth = 440.dp) {
        Row(Modifier.height(64.dp), verticalAlignment = Alignment.CenterVertically) { Logo() }
        Gap((LocalConfiguration.current.screenHeightDp * 0.08f).dp + 32.dp)
        Text("Choose a username", Modifier.padding(bottom = 8.dp), style = Type.h1, color = t.fg)
        Text("$USERNAME_HINT You can sign in with it.", Modifier.padding(bottom = 24.dp), style = Type.sm, color = t.muted)
        UnderlineField(name, { name = it }, "Username", keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false))
        error?.let { Notice(it, Modifier.padding(top = 16.dp), onDismiss = { error = null }) }
        Gap(32.dp)
        FilledBtn("Continue", ::save, Modifier.fillMaxWidth(), enabled = !saving)
    }
}

