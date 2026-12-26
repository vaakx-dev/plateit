package plateit

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.speech.RecognizerIntent
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import android.media.ExifInterface
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

private val nutrientKeys = mapOf(
    "carbs" to "carbohydrates", "protein" to "proteins", "sugar" to "sugars", "added sugar" to "added-sugars", "fibre" to "fiber",
    "saturated" to "saturated-fat", "trans" to "trans-fat", "polyunsaturated" to "polyunsaturated-fat",
    "monounsaturated" to "monounsaturated-fat", "vitamin C" to "vitamin-c", "vitamin A" to "vitamin-a",
    "vitamin D" to "vitamin-d", "vitamin B12" to "vitamin-b12", "folate" to "folates"
)

private fun JsonObject.text(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()

internal fun parseOpenFoodFacts(body: String, code: String): Food? {
    val root = try {
        json.fromJson(body, JsonObject::class.java) ?: return null
    } catch (_: JsonParseException) { return null }
    if (root.text("status") != "1") return null
    val product = root["product"]?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
    val returnedCode = root.text("code").ifEmpty { product.text("code") }
    if (returnedCode.isNotEmpty() && returnedCode.barcodeKey() != code.barcodeKey()) return null
    val name = product.text("product_name").ifBlank { product.text("product_name_en") }
    val brand = product.text("brands")
    val serving = product.text("serving_size")
    val metric = Regex("""(\d+(?:[.,]\d+)?)\s*(ml|g)\b""", RegexOption.IGNORE_CASE).find(serving)
    val labelAmount = metric?.groupValues?.get(1)?.positive()
    val amount = labelAmount ?: product.text("serving_quantity").positive()
    val unit = metric?.groupValues?.get(2) ?: product.text("serving_quantity_unit")
    val volume = unit.equals("ml", true) || unit.isEmpty() && product.text("product_quantity_unit").equals("ml", true)
    val base = amount?.takeIf { unit.isEmpty() || volume || unit.equals("g", true) } ?: 100.0
    val facts = product["nutriments"]?.takeIf { it.isJsonObject }?.asJsonObject
    fun per100(key: String) = facts?.text("${key}_100g")?.goalNumber()
    val nutrients = buildMap {
        val kcal = per100("energy-kcal") ?: (per100("energy-kj") ?: per100("energy"))?.div(4.184)
        if (kcal != null) put("kcal", kcal)
        for ((key, measure) in units) {
            val grams = per100(nutrientKeys[key] ?: key) ?: continue
            put(key, grams * when (measure) { "mg" -> 1000.0; "µg" -> 1_000_000.0; else -> 1.0 })
        }
    }.scaled(base / 100)
    if (name.isBlank() && brand.isBlank() && nutrients.isEmpty() || nutrients.values.any { !it.isFinite() }) return null
    return Food(
        id = "", name = listOf(brand, name).filter { it.isNotBlank() }.joinToString(" · "), barcode = code,
        serving = serving.takeIf { labelAmount != null } ?: "${base.input()} ${if (volume) "mL" else "g"}",
        grams = if (volume) null else base, ml = if (volume) base else null, nutrients = nutrients,
        source = "Open Food Facts · openfoodfacts.org (ODbL)"
    )
}

private suspend fun lookupProduct(code: String): Food? = withContext(Dispatchers.IO) {
    require(barcodeSeed(code) != null)
    val connection = URL("https://world.openfoodfacts.org/api/v2/product/$code.json").openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 6000
        connection.readTimeout = 10000
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("User-Agent", "plateit/${BuildConfig.VERSION_NAME} (Android; ${BuildConfig.APPLICATION_ID})")
        when (connection.responseCode) {
            404 -> null
            200 -> connection.inputStream.bufferedReader().use { parseOpenFoodFacts(it.readText(), code) }
            else -> throw IOException("Open Food Facts unavailable")
        }
    } finally { connection.disconnect() }
}

@Composable internal fun CaptureActions(app: App, search: (String) -> Unit) {
    val context = LocalContext.current
    var explain by rememberSaveable { mutableStateOf(false) }
    fun unavailable() = app.message("Voice search unavailable. Type a food name instead.")
    val voice = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val words = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
            if (words.isNullOrBlank()) app.message("No speech recognised. Try typing a food name.") else search(words)
        }
    }
    Choices(listOf("Scan barcode", "Voice search"), "") {
        if (it == "Scan barcode") app.open("Barcode") else explain = true
    }
    if (explain) Confirm("Voice search", "Android’s speech service may process your voice online. You can edit the search before choosing a food.", { explain = false }) {
        explain = false
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a food name")
        try {
            if (intent.resolveActivity(context.packageManager) == null) unavailable() else voice.launch(intent)
        } catch (_: ActivityNotFoundException) { unavailable() }
        catch (_: SecurityException) { unavailable() }
    }
}

internal class BarcodeReader {
    private val reader = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.EAN_13, BarcodeFormat.EAN_8,
            BarcodeFormat.UPC_A, BarcodeFormat.UPC_E, BarcodeFormat.CODE_128)))
    }
    private var pixels = ByteArray(0)

    fun read(buffer: java.nio.ByteBuffer, width: Int, height: Int, stride: Int): String? {
        if (pixels.size < stride * height) pixels = ByteArray(stride * height)
        if (stride < width || buffer.remaining() < (height - 1) * stride + width) return null
        buffer.get(pixels, 0, minOf(buffer.remaining(), stride * height))
        val source = PlanarYUVLuminanceSource(pixels, stride, height, 0, 0, width, height, false)
        return try {
            localBarcode(reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text)
        } catch (_: NotFoundException) { null }
        finally { reader.reset() }
    }
}

private fun Context.canUseCamera() = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

@Composable private fun Scanner(enabled: Boolean, found: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val available = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    var granted by remember { mutableStateOf(context.canUseCamera()) }
    var requested by rememberSaveable { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(RequestPermission()) { granted = it }
    if (!enabled) return
    if (!available || failed) {
        Hint("Camera unavailable. Enter the barcode below.")
        return
    }
    if (!granted) {
        LaunchedEffect(Unit) {
            if (!requested) {
                requested = true
                permission.launch(Manifest.permission.CAMERA)
            }
        }
        Hint("Enter the number below or allow camera access to scan.")
        return
    }
    val view = remember(context) { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    var camera by remember { mutableStateOf<Camera?>(null) }
    AndroidView({ view }, Modifier.fillMaxWidth().height(240.dp).clip(shape))
    camera?.takeIf { it.cameraInfo.hasFlashUnit() }?.let { device ->
        var torch by remember { mutableStateOf(false) }
        DisposableEffect(device, owner) {
            val state = device.cameraInfo.torchState
            val observer = androidx.lifecycle.Observer<Int> { torch = it == TorchState.ON }
            state.observe(owner, observer)
            onDispose { state.removeObserver(observer) }
        }
        Toggle("Torch", torch) { device.cameraControl.enableTorch(it) }
    }
    Hint("Centre the barcode in the camera view.")
    DisposableEffect(view, owner) {
        val main = ContextCompat.getMainExecutor(context)
        val worker = Executors.newSingleThreadExecutor()
        val provider = ProcessCameraProvider.getInstance(context)
        val preview = Preview.Builder().build().apply { setSurfaceProvider(view.surfaceProvider) }
        val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageRotationEnabled(true).build()
        val reader = BarcodeReader()
        var bound: ProcessCameraProvider? = null
        var active = true
        analysis.setAnalyzer(worker) { frame ->
            try {
                val y = frame.planes.first()
                val code = reader.read(y.buffer, frame.width, frame.height, y.rowStride)
                if (code != null) main.execute {
                    if (active) {
                        active = false
                        found(code)
                    }
                }
            } finally { frame.close() }
        }
        provider.addListener({
            if (active) try {
                val cameras = provider.get()
                val selector = if (cameras.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                camera = cameras.bindToLifecycle(owner, selector, preview, analysis)
                bound = cameras
            } catch (_: ExecutionException) { failed = true }
            catch (_: CameraInfoUnavailableException) { failed = true }
            catch (_: RuntimeException) { failed = true }
        }, main)
        onDispose {
            active = false
            analysis.clearAnalyzer()
            bound?.unbind(preview, analysis)
            worker.shutdown()
        }
    }
}

@Composable fun BarcodeScreen(app: App) {
    var input by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf<String?>(null) }
    val session = foodSession(app)
    val library = remember(app.data, app.catalogue) { FoodLibrary(app.data, app.catalogue) }
    val scanned = code
    if (scanned == null) {
        Page {
            Scanner(input.isBlank()) { code = it }
            Field("Barcode", input) { input = it }
            val manual = localBarcode(input.trim())
            if (input.isNotEmpty() && manual == null) Hint("Enter 6 to 14 digits or a Code 128 stock code.")
            Action("Find food", manual != null) { code = manual }
        }
        return
    }
    val product = library.byBarcode(scanned)
    Page {
        Hint("$scanned · ${app.meal} · ${app.date}")
        if (product != null) {
            Heading(product.name)
            Hint("${product.serving} · ${product.source}")
            var amount by rememberSaveable { mutableStateOf(library.amount(product).input()) }
            var unit by rememberSaveable { mutableStateOf("Servings") }
            val quantity = Quantity(amount, unit)
            AmountInput(product, quantity) { amount = it.text; unit = it.unit }
            val portion = quantity.portion(product)
            if (portion != null) {
                val facts = product.nutrients.scaled(portion.amount)
                Heading(app.data.value("kcal", facts["kcal"]))
                MacroText(facts, false)
            }
            val label = when { session.multi -> "Add to selections"; app.date > LocalDate.now() -> "Plan portion"; else -> "Log portion" }
            Action(label, portion != null) {
                if (session.multi) {
                    session.basket = session.basket + Selection(product, quantity)
                    app.back()
                } else if (portion != null) app.addPortions(listOf(portion))
            }
        } else {
            Heading("No local match")
            UnknownBarcode(scanned) { draft ->
                session.draft = draft ?: Food(barcode = scanned)
                app.open("Food", scanned)
            }
        }
        TextButton({ input = ""; code = null }) { Text("Scan another barcode") }
    }
}

@Composable private fun UnknownBarcode(code: String, create: (Food?) -> Unit) {
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Action("Create food with this barcode", !loading) { create(null) }
    if (barcodeSeed(code) == null) return
    Hint("Online lookup sends only the barcode number to openfoodfacts.org. Data licensed under ODbL.")
    OutlinedButton({
        loading = true
        error = null
        scope.launch {
            try {
                val food = lookupProduct(code)
                if (food == null) error = "Not found. Enter the details from the label." else create(food)
            } catch (_: IOException) { error = "Lookup failed. Retry or enter the label manually." }
            finally { loading = false }
        }
    }, enabled = !loading, shape = shape) { Text(if (loading) "Looking up…" else "Look up online via Open Food Facts") }
    error?.let { Hint(it) }
}

private fun Context.readLabel(uri: Uri): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    fun decode() = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    decode()
    options.inJustDecodeBounds = false
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 2400) options.inSampleSize *= 2
    val image = decode() ?: return null
    val orientation = contentResolver.openInputStream(uri)?.use { ExifInterface(it) } ?: return image
    val transform = Matrix().apply {
        when (orientation.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { postScale(-1f, 1f); postRotate(270f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { postScale(-1f, 1f); postRotate(90f) }
        }
    }
    return Bitmap.createBitmap(image, 0, 0, image.width, image.height, transform, true)
}

@Composable internal fun LabelReference() {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val directory = remember { File(context.cacheDir, "labels") }
    var capture by rememberSaveable { mutableStateOf<File?>(null) }
    var photo by rememberSaveable { mutableStateOf<Uri?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    fun remove() {
        capture?.delete()
        capture = null
        photo = null
    }
    DisposableEffect(Unit) { onDispose { if (activity?.isChangingConfigurations != true) remove() } }
    fun location(file: File) = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val camera = rememberLauncherForActivityResult(TakePicture()) { success ->
        if (success) photo = capture?.let(::location) else remove()
    }
    fun takePhoto() {
        try {
            directory.mkdirs()
            val output = File.createTempFile("label-", ".jpg", directory)
            capture = output
            camera.launch(location(output))
        } catch (_: IOException) { message = "Check free space or choose a photo." }
        catch (_: ActivityNotFoundException) { remove(); message = "No camera app. Choose a photo instead." }
        catch (_: SecurityException) { remove(); message = "Camera access unavailable. Choose a photo instead." }
    }
    val permission = rememberLauncherForActivityResult(RequestPermission()) {
        if (it) takePhoto() else message = "Camera access denied. Choose a photo or enter the values manually."
    }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { photo = it }
    val uri = photo
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (uri == null) {
            Choices(listOf("Photograph label", "Choose photo"), "") { action ->
                message = null
                if (action == "Photograph label") {
                    if (context.canUseCamera()) takePhoto() else permission.launch(Manifest.permission.CAMERA)
                } else try {
                    picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                } catch (_: ActivityNotFoundException) { message = "Photo picker unavailable. Enter the values manually." }
                catch (_: SecurityException) { message = "Photo access unavailable. Enter the values manually." }
            }
            message?.let { Hint(it) }
        } else {
            var enlarged by remember { mutableStateOf(false) }
            val bitmap by produceState<Bitmap?>(null, uri) {
                try {
                    value = withContext(Dispatchers.IO) { context.readLabel(uri) }
                } catch (_: IOException) { value = null }
                catch (_: SecurityException) { value = null }
                if (value == null) { remove(); message = "Could not read the label. Try another photo." }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                bitmap?.let {
                    Image(it.asImageBitmap(), "Enlarge nutrition label", Modifier.weight(1f).height(120.dp).clickable { enlarged = true })
                    if (enlarged) Dialog({ enlarged = false }) {
                        Image(it.asImageBitmap(), "Close nutrition label", Modifier.fillMaxSize().clickable { enlarged = false })
                    }
                }
                TextButton({ remove() }) { Text("Remove photo") }
            }
        }
    }
}
