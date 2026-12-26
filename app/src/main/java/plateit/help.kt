package plateit

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Paint
import android.hardware.*
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.Window
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.resume
import kotlin.math.sqrt

internal class ShakeDetector {
    private var lastReport = -30000L
    private var peak = -1000L
    private var direction: DoubleArray? = null
    private var sample = -1000L

    fun reset() {
        peak = -1000L
        direction = null
    }

    fun detect(now: Long, accelerationSquared: Double): Boolean {
        if (now - lastReport < 30000 || accelerationSquared < 256 || now - peak < 100) return false
        val paired = now - peak <= 800
        peak = now
        if (paired) lastReport = now
        return paired
    }

    fun detect(now: Long, x: Double, y: Double, z: Double): Boolean {
        val squared = x * x + y * y + z * z
        if (squared < 256 || now - lastReport < 30000) return false
        if (now - sample > 800) reset()
        val previous = direction
        val magnitude = sqrt(squared)
        if (previous != null) {
            val dot = (x * previous[0] + y * previous[1] + z * previous[2]) / magnitude
            if (dot > -0.6 || now - sample < 100) return false
        }
        direction = doubleArrayOf(x / magnitude, y / magnitude, z / magnitude)
        sample = now
        return previous != null && detect(now, squared)
    }
}

@Composable fun ShakeListener(app: App) {
    val owner = LocalLifecycleOwner.current
    val view = LocalView.current
    val detector = app.shakeDetector
    var asking by rememberSaveable(app.route.key) { mutableStateOf(false) }
    if (asking) {
        ReportPrompt(app) { asking = false }
        return
    }
    if (!app.data.started || app.data.pref("shake") != "true" || app.error != null ||
        app.route.title in listOf("Welcome", "Opening", "Getting started", "Report a problem")) return
    DisposableEffect(owner, app.route.key) {
        val manager = view.context.getSystemService(SensorManager::class.java)
        val sensor = manager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION) ?: manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        var gravity: FloatArray? = null
        val listener = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            override fun onSensorChanged(event: SensorEvent) {
                if (!view.hasWindowFocus()) { detector.reset(); return }
                val values = event.values
                if (event.sensor.type == Sensor.TYPE_ACCELEROMETER) {
                    val base = gravity ?: values.clone().also { gravity = it }
                    for (axis in 0..2) base[axis] += (values[axis] - base[axis]) * 0.15f
                }
                fun linear(axis: Int) = (values[axis] - (gravity?.get(axis) ?: 0f)).toDouble()
                if (detector.detect(SystemClock.elapsedRealtime(), linear(0), linear(1), linear(2))) asking = true
            }
        }
        fun stop() {
            manager.unregisterListener(listener)
            detector.reset()
            gravity = null
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && sensor != null) manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
            if (event == Lifecycle.Event.ON_PAUSE) stop()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); stop() }
    }
}

private suspend fun Window.capture(): Bitmap? {
    if (attributes.flags and FLAG_SECURE != 0 || !decorView.isLaidOut) return null
    val image = Bitmap.createBitmap(decorView.width, decorView.height, Bitmap.Config.ARGB_8888)
    return suspendCancellableCoroutine { continuation ->
        try {
            PixelCopy.request(this, image, { status -> continuation.resume(image.takeIf { status == PixelCopy.SUCCESS }) }, Handler(Looper.getMainLooper()))
        } catch (_: IllegalArgumentException) { continuation.resume(null) }
    }
}

@Composable private fun ReportPrompt(app: App, dismiss: () -> Unit) {
    val window = LocalActivity.current?.window
    val scope = rememberCoroutineScope()
    var include by remember { mutableStateOf(false) }
    var capturing by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = dismiss, title = { Heading("Report a problem?") }, shape = shape, text = {
        Column {
            Hint("Review the report before saving or sharing. Nothing is sent automatically.")
            Toggle("Include redacted screenshot", include) { include = it }
            if (include) Hint("Capture this screen now and cover private details before sharing.")
        }
    }, dismissButton = { TextButton(dismiss) { Text("Cancel") } }, confirmButton = {
        TextButton({
            capturing = true
            scope.launch {
                val image = if (include) window?.capture() else null
                if (include && image == null) app.message("Screenshot unavailable. Check your privacy settings.")
                app.reportScreenshot = image
                dismiss()
                app.open("Report a problem")
            }
        }, enabled = !capturing) { Text("Continue") }
    })
}

private fun zipFiles(files: Map<String, ByteArray>): ByteArray {
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { zip ->
        for ((name, body) in files) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(body)
            zip.closeEntry()
        }
    }
    return bytes.toByteArray()
}

fun report(text: String, screenshot: ByteArray? = null): ByteArray = zipFiles(buildMap {
    put("report.txt", text.toByteArray())
    if (screenshot != null) put("screenshot.png", screenshot)
})

private suspend fun Context.shareReport(zip: ByteArray) {
    val uri = withContext(Dispatchers.IO) {
        val directory = File(cacheDir, "reports")
        directory.mkdirs()
        val expired = System.currentTimeMillis() - 86400000L
        directory.listFiles()?.filter { it.lastModified() < expired }?.forEach { it.delete() }
        val file = File.createTempFile("plateit-report-", ".zip", directory)
        file.writeBytes(zip)
        FileProvider.getUriForFile(this@shareReport, "$packageName.fileprovider", file)
    }
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "application/zip"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri("plateit report", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    startActivity(Intent.createChooser(send, "Share ZIP"))
}

@Composable private fun Screenshot(bitmap: Bitmap, editable: Boolean) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    var revision by remember(bitmap) { mutableIntStateOf(0) }
    val drawing = if (!editable) Modifier else Modifier.pointerInput(bitmap) {
        val target = android.graphics.Canvas(bitmap)
        val brush = Paint().apply {
            color = android.graphics.Color.BLACK
            strokeCap = Paint.Cap.ROUND
            strokeWidth = bitmap.width * 0.065f
        }
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            val scale = bitmap.width.toFloat() / size.width
            var last = down.position * scale
            target.drawPoint(last.x, last.y, brush)
            revision++
            do {
                val touch = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                touch.consume()
                val next = touch.position * scale
                target.drawLine(last.x, last.y, next.x, next.y, brush)
                last = next
                revision++
            } while (touch.pressed)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = androidx.compose.ui.Alignment.Center) {
        val ratio = bitmap.width.toFloat() / bitmap.height
        Canvas(Modifier.width(minOf(maxWidth, 420.dp * ratio)).aspectRatio(ratio).then(drawing).semantics {
            contentDescription = if (editable) "Draw over sensitive areas to hide them" else "Screenshot included in ZIP"
        }) {
            revision
            drawImage(image, dstSize = IntSize(size.width.toInt(), size.height.toInt()))
        }
    }
}

private class Review(val text: String, val imageBytes: Int?, val zip: ByteArray)

@Composable private fun ReportProblem(app: App, version: String) {
    val context = LocalContext.current
    val window = LocalActivity.current?.window
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf("") }
    var display by rememberSaveable { mutableStateOf(false) }
    var draft by remember { mutableStateOf<Review?>(null) }
    var preparing by remember { mutableStateOf(false) }
    val screenshot = app.reportScreenshot
    val review = draft
    BackHandler(review != null) { draft = null }
    if (review != null) {
        Page {
            Heading("report.txt · ${review.text.toByteArray().size} bytes")
            Group { Text(review.text) }
            if (screenshot != null) {
                Heading("screenshot.png · ${review.imageBytes} bytes")
                Screenshot(screenshot, editable = false)
            }
            Hint("ZIP · ${review.zip.size} bytes. Unencrypted. Nothing is uploaded automatically.")
            Download(app, "Save ZIP", "plateit-report.zip", "application/zip") { review.zip }
            Action("Share ZIP") {
                scope.launch {
                    try { context.shareReport(review.zip) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { app.error = "Could not share this report. Save the ZIP instead." }
                }
            }
            TextButton({ draft = null }) { Text("Edit report") }
        }
        return
    }
    Page {
        Heading("What went wrong?")
        OutlinedTextField(text, { text = it.take(2000) }, Modifier.fillMaxWidth(), minLines = 4, maxLines = 12,
            shape = shape, label = { Text("Describe what happened") }, supportingText = { Text("${text.length}/2000") })
        Hint("Leave out personal and health details.")
        Toggle("Include display details", display) { display = it }
        Hint("Window size and colour mode")
        Toggle("Include redacted screenshot", screenshot != null) { include ->
            if (preparing) return@Toggle
            if (!include) app.reportScreenshot = null
            else scope.launch {
                preparing = true
                app.reportScreenshot = window?.capture()
                if (app.reportScreenshot == null) app.error = "Cannot capture this window. Check your privacy settings."
                preparing = false
            }
        }
        if (screenshot != null) {
            Hint("Draw black strokes over private details. Check the image before sharing.")
            Screenshot(screenshot, editable = !preparing)
        }
        val config = context.resources.configuration
        val mode = if (colors.onSurface == Color(0xff141414)) "Light" else "Dark"
        Action("Review ZIP", text.isNotBlank() && !preparing) {
            val body = "plateit $version\n\n$text" + if (display) "\n\nWindow: ${config.screenWidthDp} × ${config.screenHeightDp} dp\nMode: $mode" else ""
            preparing = true
            scope.launch {
                try {
                    draft = withContext(Dispatchers.Default) {
                        val png = screenshot?.let {
                            val bytes = ByteArrayOutputStream()
                            check(it.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                            bytes.toByteArray()
                        }
                        Review(body, png?.size, report(body, png))
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { app.error = "Could not prepare the ZIP. Try again without a screenshot." }
                finally { preparing = false }
            }
        }
        Toggle("Shake to report", app.data.pref("shake") == "true") { app.pref("shake", it.toString()) }
    }
}

@Composable private fun UpdateSettings(app: App) {
    val updates = app.updates
    val browser = LocalUriHandler.current
    Heading("Updates")
    Group {
        Item("Version ${BuildConfig.VERSION_NAME}", updates.summary)
        Item("Check for updates", onClick = if (updates.busy) null else ({ updates.check() }))
        if (updates.installable) Item("Install update", onClick = updates::install)
        updates.notes?.let { url ->
            Item("What's new") {
                try { browser.openUri(url) }
                catch (_: IllegalArgumentException) { app.message("Couldn’t open the release notes.") }
            }
        }
        Toggle("Check automatically", updates.automatic, updates::autoCheck)
        Hint("Checks for a new version up to twice a day.")
    }
    Heading("Update channel")
    Group {
        Choices(UpdateChannel.entries.map { it.name }, updates.channel.name, enabled = !updates.downloading) {
            updates.choose(UpdateChannel.valueOf(it))
        }
        Hint("Release is best for everyday use. Dev gets new changes early.")
    }
}

@Composable fun HelpScreen(app: App) {
    val context = LocalContext.current
    val version = BuildConfig.VERSION_NAME
    if (app.route.title == "Report a problem") {
        ReportProblem(app, version)
        return
    }
    Page {
        when (app.route.title) {
            "About" -> {
                Brand()
                UpdateSettings(app)
                Heading("Food data")
                Text(remember { context.assets.open("AFCD.txt").bufferedReader().use { it.readText() } })
                Download(app, "Save adapted AFCD dataset", "afcd.zip", "application/zip") {
                    zipFiles(listOf("afcd.json", "AFCD.txt").associateWith { name ->
                        context.assets.open(name).use { it.readBytes() }
                    })
                }
            }
            else -> {
                var query by rememberSaveable { mutableStateOf("") }
                Field("Search help",query) { query = it }
                mapOf("Log food" to "Use + beside a meal. Tap a food to review its source, serving size and nutrients before saving.","Recipes" to "In Log food choose Recipe. Add ingredients, servings and final cooked grams. Edit a private copy for a new batch. Past entries keep their original values.","Planning" to "Choose a future date. Planned entries do not count towards intake until you confirm them in Diary.","Backups" to "Save an encrypted file from Backup & transfer. Store the passphrase separately. A CSV cannot restore the app.").filter { (k,v) -> "$k $v".contains(query,true) }.forEach { (k,v) -> Group { Heading(k); Text(v) } }
                Item("About", "Food sources and version") { app.open("About") }; Item("Report a problem") { app.open("Report a problem") }
            }
        }
    }
}
