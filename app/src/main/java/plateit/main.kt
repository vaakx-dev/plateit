package plateit

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.speech.RecognizerIntent
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.fragment.app.FragmentActivity
import java.time.LocalDate

fun loadCatalogue(context: Context): List<Food> = context.assets.open("afcd.json").bufferedReader().use { json.fromJson(it, Array<Food>::class.java).toList() }

class MainActivity : FragmentActivity() {
    private val app by viewModels<App>()
    private var externalRequest: Int? = null
    private var resumed by mutableStateOf(false)
    private var prompting by mutableStateOf(false)
    private var unlockError by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            val dark = when (app.data.pref("appearance")) { "Light" -> false; "Dark" -> true; else -> isSystemInDarkTheme() }
            val secureRecents = Build.VERSION.SDK_INT >= 33 || app.data.pref("secureRecents") == "true"
            val lock = app.data.started && app.data.pref("appLock") == "true"
            PlateitTheme(app, dark) {
                val page = colors.background.toArgb()
                val surface = colors.surface.toArgb()
                DisposableEffect(dark, secureRecents, lock) {
                    fun style(color: Int) = if (dark) SystemBarStyle.dark(color) else SystemBarStyle.light(color, color)
                    enableEdgeToEdge(statusBarStyle = style(page), navigationBarStyle = style(surface))
                    applyWindowPrivacy(window, secureRecents, lock)
                    if (!lock) app.unlocked = false
                    onDispose { }
                }
                val locked = lock && !app.unlocked
                if (locked) {
                    AppLockScreen(unlockError, ::unlock)
                    LaunchedEffect(resumed) { if (resumed && unlockError.isBlank()) unlock() }
                }
                key(app.session) { Plateit(app, locked) }
            }
        }
    }

    private fun unlock() {
        if (!resumed || prompting) return
        prompting = true
        unlockError = ""
        promptAppUnlock(this, onSuccess = { prompting = false; app.unlocked = true }, onError = { prompting = false; unlockError = it })
    }

    override fun onPostResume() { super.onPostResume(); resumed = true }
    override fun onPause() { resumed = false; super.onPause() }
    override fun onStop() {
        if (!isChangingConfigurations && externalRequest == null) {
            app.unlocked = false
            unlockError = ""
        }
        super.onStop()
    }

    @Deprecated("Use the AndroidX Activity Result API")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        super.startActivityForResult(intent, requestCode, options)
        if (requestCode >= 0 && intent.action in setOf(Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_CREATE_DOCUMENT,
                MediaStore.ACTION_IMAGE_CAPTURE, RecognizerIntent.ACTION_RECOGNIZE_SPEECH)) externalRequest = requestCode
    }

    @Deprecated("Activity result callbacks are dispatched by AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (externalRequest == requestCode) externalRequest = null
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        val title = intent.getStringExtra("reminder_route_title") ?: return
        val arg = intent.getStringExtra("reminder_route_arg") ?: return
        app.reminder(title, arg)
    }
}

@Composable private fun PlateitTheme(app: App, dark: Boolean, content: @Composable () -> Unit) {
    val ink = Color(if (dark) 0xfff2f2f2 else 0xff141414)
    val page = Color(if (dark) 0xff141414 else 0xffeeeeee)
    val surface = Color(if (dark) 0xff1f1f1f else 0xffffffff)
    val contrast = app.data.pref("contrast") == "true"
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = ink, onPrimary = page, background = page, onBackground = ink, surface = surface,
        onSurface = ink, surfaceContainer = surface, surfaceContainerHigh = surface, secondaryContainer = ink,
        onSecondaryContainer = page, onSurfaceVariant = if (contrast) ink else Color(if (dark) 0xffaaaaaa else 0xff606060),
        outline = if (contrast) ink else Color(if (dark) 0xff999999 else 0xff757575),
        surfaceContainerHighest = Color(if (dark) 0xff343434 else 0xffeaeaea),
        outlineVariant = if (contrast) ink else Color(if (dark) 0xff343434 else 0xffdddddd)
    )
    val density = LocalDensity.current
    val scale = if (app.data.pref("large") == "true") 1.2f else 1f
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale * scale)) {
        MaterialTheme(colorScheme = scheme, typography = Typography(bodyLarge = Typography().bodyMedium), content = content)
    }
}

@Composable private fun Header(app: App, nav: Boolean) {
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    Column(Modifier.statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (app.stack.size > 1) IconButton({ dispatcher?.onBackPressed() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            Text(app.route.title, Modifier.weight(1f).padding(start = 8.dp).semantics { heading() }, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            if (nav) {
                val count = remember(app.data.entries, LocalDate.now()) { streak(app.data) }
                if (app.data.pref("streak") != "false") TextButton({ app.open("Streak") }) { Icon(Icons.Outlined.LocalFireDepartment, "Streak"); Text(count.toString()) }
                IconButton({ app.open("More") }, Modifier.semantics { contentDescription = "More" }) {
                    val initials = app.data.pref("initials").trim().take(2)
                    if (initials.isEmpty()) Icon(Icons.Outlined.AccountCircle, null, Modifier.size(28.dp))
                    else Box(Modifier.size(34.dp).background(colors.onSurface, CircleShape), contentAlignment = Alignment.Center) {
                        Text(initials, color = colors.surface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
            }
        }
        HorizontalDivider()
    }
}

@Composable private fun UpdateBanner(updates: Updates) {
    val text = updates.banner ?: return
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), shape = shape,
        border = BorderStroke(1.dp, colors.outlineVariant), shadowElevation = 2.dp
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f).semantics {
                if (!updates.downloading) liveRegion = LiveRegionMode.Polite
            }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            if (updates.installable) TextButton(updates::install) { Text("Install") }
            IconButton(updates::dismiss) { Icon(Icons.Outlined.Close, "Not now") }
        }
    }
}

@Composable private fun Navigation(app: App) {
    Surface {
        Column {
            HorizontalDivider(thickness = 1.dp, color = colors.outlineVariant)
            Row(Modifier.navigationBarsPadding().fillMaxWidth().padding(start = 4.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).selectableGroup()) {
                    tabTitles.forEach { title ->
                        val active = title == app.route.title
                        val tint = if (active) colors.onSurface else muted
                        val icon = when (title) {
                            "Today" -> Icons.Outlined.Today
                            "Diary" -> Icons.AutoMirrored.Outlined.MenuBook
                            else -> Icons.Outlined.BarChart
                        }
                        Column(Modifier.weight(1f).selectable(selected = active, role = Role.Tab, onClick = {
                            if (active && title == "Today") app.date = LocalDate.now() else app.home(title)
                        }).padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(icon, null, tint = tint)
                            Text(title, fontSize = 12.sp, color = tint, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
                        }
                    }
                }
                FilledIconButton({ app.log() }, shape = shape, modifier = Modifier.size(48.dp)) { Icon(Icons.Outlined.Add, "Log food") }
            }
        }
    }
}

@Composable private fun Plateit(app: App, locked: Boolean) {
    val holder = rememberSaveableStateHolder()
    val route = app.route
    var previous by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(app.stack) {
        val active = app.stack.mapTo(mutableSetOf()) { it.key }
        (previous - active).filterNot { it.startsWith("tab:") }.forEach(holder::removeState)
        previous = active
    }
    if (locked) return
    val nav = app.data.started && route.title in tabTitles && route.arg.isBlank()
    BackHandler(app.stack.size > 1) { app.back() }
    Scaffold(Modifier.imePadding(), snackbarHost = { SnackbarHost(app.messages) }, topBar = {
        if (route.title !in listOf("Welcome", "Opening")) Header(app, nav)
    }, bottomBar = { if (nav) Column { UpdateBanner(app.updates); Navigation(app) } }) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            holder.SaveableStateProvider(route.key) {
                when (route.title) {
                    "Opening" -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    "Recovery" -> Recovery(app)
                    "Welcome", "Getting started" -> Welcome(app)
                    "Today", "Diary", "Streak" -> DiaryScreen(app)
                    "Barcode" -> BarcodeScreen(app)
                    "Reminders" -> RemindersScreen(app)
                    "Apps & Devices" -> AppsDevicesScreen(app)
                    "Plan week" -> PlannerScreen(app)
                    "Log food", "Library", "Portion", "Food", "Recipe", "Meal", "Quick add" -> {
                        if (app.catalogueLoading) CircularProgressIndicator(Modifier.align(Alignment.Center)) else FoodScreen(app)
                    }
                    "Nutrition", "Weekly report", "History" -> NutritionScreen(app)
                    "Measurements", "Track", "Weight" -> TrackScreen(app)
                    "Backup & transfer", "Import MyFitnessPal" -> TransferScreen(app)
                    "Report a problem", "Help", "About" -> HelpScreen(app)
                    else -> SettingsScreen(app)
                }
            }
            if (app.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
    app.error?.let { AlertDialog({ app.error = null }, text = { ErrorHint(it) }, confirmButton = { TextButton({ app.error = null }) { Text("Close") } }) }
    ShakeListener(app)
}

@Composable private fun Recovery(app: App) {
    var erase by rememberSaveable { mutableStateOf(false) }
    Page {
        Heading("Could not open your diary")
        Text("No records were changed. Try again or choose an encrypted plateit backup.")
        Action("Retry", !app.busy, app::retry)
        Group {
            Item("Restore a backup") { app.open("Backup & transfer") }
            Item("Start fresh", "Delete local records and the recovery copy") { erase = true }
        }
    }
    if (erase) Confirm("Start fresh?", "Delete all local records and the recovery copy? This cannot be undone.", { erase = false }) {
        erase = false
        app.erase()
    }
}

@Composable fun Brand() {
    val light = colors.background.luminance() > 0.5f
    val plateTint = if (light) Color(0xFF1F9D5D) else Color(0xFF53E69B)
    Row(
        Modifier.semantics(mergeDescendants = true) {
            contentDescription = "plateit"
            heading()
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            "plate",
            Modifier.clearAndSetSemantics { },
            fontWeight = FontWeight.Black,
            fontSize = 32.sp,
            letterSpacing = (-1.1).sp
        )
        Box(Modifier.size(42.dp)) {
            Icon(painterResource(R.drawable.portion_plate), null, Modifier.fillMaxSize(), tint = plateTint)
            Icon(painterResource(R.drawable.portion_it), null, Modifier.fillMaxSize(), tint = colors.onSurface)
        }
    }
}

private fun App.explore() {
    val prefixes = listOf("banana,", "bread,", "rice,", "chicken,", "apple,", "yoghurt,")
    val sample = catalogue.filter { food -> food.id.endsWith(":g") && prefixes.any { food.name.startsWith(it, true) } }
    if (sample.isEmpty()) { error = "No example foods available."; return }
    val today = LocalDate.now()
    val example = Diary(started = true, example = true, prefs = data.prefs.filterKeys { it in setOf("weight", "energy", "appLock", "secureRecents") })
    val entries = (0..6).flatMap { day -> example.meals.take(3).mapIndexed { index, slot ->
        Entry(date = today.minusDays(day.toLong()).toString(), meal = slot, food = sample[(day * 7 + index * 19) % sample.size])
    } }
    val weights = listOf(0, 2, 5, 6).map { day -> Reading(date = today.minusDays(day.toLong()).toString(), value = 74.0 + day * 0.15, unit = "kg", source = "Example") }
    save(example.copy(entries = entries, readings = weights), replacement = true) { date = today; home() }
}

@Composable private fun Welcome(app: App) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    val started = app.data.started
    Page {
        if (!started) Spacer(Modifier.height(32.dp))
        Brand()
        Heading("Your diary stays on this device.")
        Group {
            Item("Energy"); Choices(listOf("kcal", "kJ"), app.data.pref("energy", "kcal")) { app.pref("energy", it) }
            Item("Weight"); Choices(listOf("kg", "lb"), app.data.pref("weight", "kg")) { app.pref("weight", it) }
        }
        Action(if (started) "Return to diary" else "Start empty", !app.busy) {
            if (started) app.home() else app.save(app.data.copy(started = true)) { app.home() }
        }
        Group {
            Item("Set goals", "Optional") { app.open("Goals") }
            Item("Import MyFitnessPal") { app.open("Import MyFitnessPal") }
            Item("Restore a backup") { app.open("Backup & transfer") }
            val explore: (() -> Unit)? = if (app.catalogueLoading || app.busy) null else ({
                if (app.data != Diary()) confirm = true else app.explore()
            })
            Item("Explore an example week", if (app.catalogueLoading) "Loading foods…" else "Separate sample diary. Clear before importing.", onClick = explore)
            Item("About plateit") { app.open("About") }
        }
    }
    if (confirm) Confirm("Explore an example week?", "Replace your diary, goals and settings with examples? Only energy, weight and privacy settings carry over.", { confirm = false }) {
        confirm = false
        app.explore()
    }
}
