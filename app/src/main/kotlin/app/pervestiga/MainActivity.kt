package app.pervestiga

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import app.pervestiga.ui.OutputViewer
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.navigation.compose.rememberNavController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.navArgument
import app.pervestiga.core.Gate
import app.pervestiga.core.afterDeleteRoute
import app.pervestiga.core.HOME_ROUTE
import app.pervestiga.core.nextGate
import app.pervestiga.core.projectRoute
import app.pervestiga.core.MAP_ROUTE
import app.pervestiga.core.mapRoute
import app.pervestiga.core.noteRoute
import app.pervestiga.core.parseDepth
import app.pervestiga.core.suggestUsername
import app.pervestiga.data.Backend
import app.pervestiga.data.Profile
import app.pervestiga.ui.PervestigaTheme
import app.pervestiga.ui.NoteListScreen
import app.pervestiga.ui.LoginScreen
import app.pervestiga.ui.NoteMapScreen
import app.pervestiga.ui.NoteScreen
import app.pervestiga.ui.OUTPUT_ROUTE
import app.pervestiga.ui.OutputScreen
import app.pervestiga.ui.SettingsScreen
import app.pervestiga.ui.WelcomeScreen
import app.pervestiga.ui.isDark
import app.pervestiga.ui.t
import io.github.jan.supabase.auth.status.SessionStatus

class MainActivity : ComponentActivity() {
    /** Back from connecting AI or Hugging Face in the browser (pervestiga://connected). */
    private fun handleConnectReturn(intent: android.content.Intent?) {
        val uri = intent?.data
        if (app.pervestiga.data.Connections.isReturn(uri)) app.pervestiga.data.Connections.handle(this, uri!!)
    }

    override fun onStart() { super.onStart(); app.pervestiga.ui.PageOver.shown(this); app.pervestiga.data.NoteFolder.look(); kotlin.concurrent.thread { app.pervestiga.run.PhoneMachines.filesOpened(this) } }
    override fun onStop() { super.onStop(); app.pervestiga.ui.PageOver.gone(this) }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleConnectReturn(intent)
        app.pervestiga.data.SharedIn.accept(this, intent)
        app.pervestiga.data.OpenedNote.accept(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleConnectReturn(intent)
        if (savedInstanceState == null) { // not again when the screen turns
            app.pervestiga.data.SharedIn.accept(this, intent)
            app.pervestiga.data.OpenedNote.accept(intent)
        }
        setContent {
            PervestigaTheme {
                val dark = isDark()
                LaunchedEffect(dark) {
                    val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                }
                Box(Modifier.fillMaxSize().background(t.bg).safeDrawingPadding().imePadding()) { AppRoot(); app.pervestiga.ui.GitHubNeeded() }
            }
        }
    }
}

/** The app is the same with an account and without: the notes are on this phone. Signing in opens over it, when something needs an account. */
@Composable
private fun AppRoot() {
    // Gate, not the raw status: supabase-kt goes back to Initializing whenever the app is
    // backgrounded, which used to drop the signed-in tree and reset the user to All notes.
    val gate by produceState(Gate.Loading) {
        Backend.session.collect { status ->
            val signedIn = when (status) {
                is SessionStatus.Authenticated, is SessionStatus.RefreshFailure -> true
                is SessionStatus.NotAuthenticated -> false
                else -> null
            }
            value = nextGate(value, signedIn)
        }
    }
    if (gate != Gate.Loading) Main(gate == Gate.SignedIn) // loading the saved session: just the background
}

private const val SWEPT_KEY = "outputs_swept"
private const val SWEEP_EVERY_MS = 24 * 60 * 60_000L

@Composable
private fun Main(signedIn: Boolean) {
    // Notifications for notes shared with you: Android 13+ asks once (the system remembers the answer).
    val notifyAsk = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(signedIn) {
        if (signedIn && android.os.Build.VERSION.SDK_INT >= 33 && !app.pervestiga.data.InviteAlerts.allowed(ctx)) notifyAsk.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }
    var profile by remember { mutableStateOf<Profile?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var generation by remember { mutableStateOf(0) }
    LaunchedEffect(signedIn, generation) {
        loaded = false
        profile = null
        if (!signedIn) return@LaunchedEffect
        profile = runCatching { Backend.profile() }.getOrNull()
        loaded = true
    }
    val username = profile?.username.orEmpty()
    // What the sign-in was opened for goes on once there is an account with a name.
    val asked by app.pervestiga.data.SignIn.asked.collectAsState()
    LaunchedEffect(signedIn, username) { if (signedIn && username.isNotBlank()) app.pervestiga.data.SignIn.done() }
    val nav = rememberNavController()
    val online = app.pervestiga.ui.rememberOnline()
    // Send what was changed offline, then keep the whole account on the phone, current: when the
    // app opens, whenever it comes back to the front, and every minute while it's in view (each
    // sync costs only what changed; also when the network comes back: data/Offline.kt).
    LaunchedEffect(signedIn) { if (signedIn) runCatching { app.pervestiga.data.Offline.syncAccount() } }
    LaunchedEffect(Unit) { runCatching { Backend.emptyOld() } }
    // Android 10 and earlier: the notes can only be in Documents, and be found there, once the user lets the app.
    val found by app.pervestiga.data.NoteFolder.waiting.collectAsState()
    val some = app.pervestiga.data.Offline.data.collectAsState().value.notes.isNotEmpty()
    LaunchedEffect(found, some) { app.pervestiga.data.NoteFolder.askOnce() }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                app.pervestiga.data.Offline.syncSoon(15_000)
                kotlinx.coroutines.delay(60_000)
            }
        }
    }
    // Once a day, a moment after opening: remove run files whose cells are gone (Backend.sweepLeftoverOutputs).
    LaunchedEffect(signedIn) {
        if (!signedIn) return@LaunchedEffect
        kotlinx.coroutines.delay(5_000)
        val prefs = ctx.getSharedPreferences("pervestiga", android.content.Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(SWEPT_KEY, 0L) >= SWEEP_EVERY_MS) {
            prefs.edit().putLong(SWEPT_KEY, now).apply()
            try { app.pervestiga.data.Backend.sweepLeftoverOutputs() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {}
        }
    }
    // Files shared from another app: the Data screen asks whether to add them.
    LaunchedEffect(nav) { app.pervestiga.data.SharedIn.files.collect { if (it.isNotEmpty() && nav.currentDestination?.route != "data") nav.tab("data") } }
    // A tap on the Assistant's notification: its note, unless it's the one on the screen.
    LaunchedEffect(nav) {
        app.pervestiga.data.OpenedNote.note.collect {
            val id = app.pervestiga.data.OpenedNote.take() ?: return@collect
            if (nav.currentBackStackEntry?.arguments?.getString("id") != id) nav.navigate(noteRoute(id, null))
        }
    }
    val route = nav.currentBackStackEntryAsState().value?.destination?.route
    val tab = app.pervestiga.core.tabOf(route)
    androidx.compose.runtime.CompositionLocalProvider(app.pervestiga.ui.LocalUsername provides username, app.pervestiga.ui.LocalSignedIn provides signedIn, app.pervestiga.ui.LocalNav provides nav) {
    Box(Modifier.fillMaxSize()) {
    androidx.compose.foundation.layout.Column {
    app.pervestiga.ui.OfflineBar(online, Modifier.statusBarsPadding())
    NavHost(nav, startDestination = "home", modifier = Modifier.weight(1f)) {
        composable("home") { List(nav, null) }
        composable("project/{id}") { List(nav, it.arguments?.getString("id")) }
        composable(
            "note/{id}?cell={cell}",
            arguments = listOf(androidx.navigation.navArgument("cell") { type = androidx.navigation.NavType.StringType; nullable = true; defaultValue = null }),
        ) { NoteScreen(it.arguments?.getString("id").orEmpty(), nav, it.arguments?.getString("cell")) }
        composable(OUTPUT_ROUTE, arguments = listOf(navArgument("n") { type = NavType.IntType })) {
            val a = it.arguments!!
            OutputScreen(a.getString("note").orEmpty(), a.getString("cell").orEmpty(), a.getInt("n"), onBack = { nav.popBackStack() }, onHome = { nav.home() })
        }
        composable("settings") { SettingsScreen { nav.home() } }
        composable("data") { app.pervestiga.ui.DataScreen(onHome = { nav.home() }, onSettings = { nav.navigate("settings") }) }
        composable("models") { app.pervestiga.ui.ModelsScreen(onHome = { nav.home() }, onSettings = { nav.navigate("settings") }) }
        composable("figures") { app.pervestiga.ui.FiguresScreen(onHome = { nav.home() }, onSettings = { nav.navigate("settings") }, onOpen = { noteId, cellId -> nav.navigate("note/$noteId?cell=$cellId") }) }
        composable("deleted") { app.pervestiga.ui.RecentlyDeletedScreen { nav.home() } }
        composable(
            MAP_ROUTE,
            arguments = listOf(
                navArgument("focus") { type = NavType.StringType; nullable = true; defaultValue = null },
                navArgument("depth") { type = NavType.StringType; nullable = true; defaultValue = null },
            ),
        ) {
            val focus = it.arguments?.getString("focus")?.takeIf(String::isNotEmpty)
            NoteMapScreen(
                focus = focus,
                initialDepth = parseDepth(it.arguments?.getString("depth")),
                onHome = { nav.home() },
                onOpenNote = { id -> nav.navigate(noteRoute(id)) },
                onMapAround = { id -> nav.navigate(mapRoute(id)) },
            )
        }
    }
    // Hidden while typing (the keyboard is up), as phone apps do.
    val typing = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    app.pervestiga.ui.CloudDialog()
    app.pervestiga.ui.SpendDialog()
    app.pervestiga.ui.UndoBar()
    if (tab != null && !typing) app.pervestiga.ui.TabBar(tab) { id -> nav.tab(id) }
    }
    // Over the screen it was asked for on, which is as it was when this closes.
    val why = asked
    if (!signedIn && why != null) Over({ app.pervestiga.data.SignIn.close() }) { LoginScreen(why) { app.pervestiga.data.SignIn.close() } }
    // Every account has a username: a new one through Google chooses it here.
    else if (signedIn && loaded && username.isBlank()) Over({ (ctx as? android.app.Activity)?.moveTaskToBack(true) }) { WelcomeScreen(suggestUsername(Backend.email())) { generation++ } }
    }
    }
}

/** A whole screen over the others, which stay as they are under it. */
@Composable
private fun Over(onBack: () -> Unit, content: @Composable () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    Box(Modifier.fillMaxSize().background(t.bg).pointerInput(Unit) { detectTapGestures {} }) { content() }
}

/** Opens a main place from the tab bar: one copy of it, over All notes (so Back returns there). */
fun NavHostController.tab(id: String) {
    if (id == "notes") return home()
    val route = app.pervestiga.core.TABS.first { it.first == id }.second
    navigate(route) { popUpTo(HOME_ROUTE); launchSingleTop = true }
}

@Composable
private fun List(nav: NavHostController, projectId: String?) = NoteListScreen(
    projectId = projectId,
    onOpenNote = { nav.navigate("note/$it") },
    onOpenNoteAt = { id, cell -> nav.navigate(noteRoute(id, cell)) },
    onOpenProject = { nav.navigate("project/$it") },
    onHome = { nav.home() },
    onSettings = { nav.navigate("settings") },
    onProjectGone = { nav.home() },
    onOpenRecentlyDeleted = { nav.navigate("deleted") },
)

fun NavHostController.home() {
    if (!popBackStack(HOME_ROUTE, inclusive = false)) navigate(HOME_ROUTE)
}

/** A project's list, on top of home (the note's back link and where deleting a filed note lands). */
fun NavHostController.project(id: String) = navigate(projectRoute(id)) { popUpTo(HOME_ROUTE) }

/** After deleting a note: its project's list when it was filed in one, else All notes. */
fun NavHostController.leaveDeletedNote(projectId: String?) =
    afterDeleteRoute(projectId).let { if (it == HOME_ROUTE) home() else navigate(it) { popUpTo(HOME_ROUTE) } }
