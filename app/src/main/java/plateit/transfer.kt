package plateit

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*

private suspend fun ContentResolver.removeIncomplete(uri: Uri): Boolean = withContext(NonCancellable + Dispatchers.IO) {
    try {
        DocumentsContract.deleteDocument(this@removeIncomplete, uri)
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { false }
}

@Composable fun Download(app: App, label: String, filename: String, type: String, enabled: Boolean = true, bytes: () -> ByteArray) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var writing by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<ByteArray?>(null) }
    val launcher = rememberLauncherForActivityResult(CreateDocument(type)) { uri ->
        val output = pending
        pending = null
        if (uri == null) {
            writing = false
            return@rememberLauncherForActivityResult
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var complete = false
            try {
                if (output == null) {
                    app.error = "The export was interrupted. Start it again."
                    return@launch
                }
                withContext(Dispatchers.IO) {
                    requireNotNull(resolver.openOutputStream(uri, "w")).use { it.write(output) }
                    complete = true
                }
                app.message("File saved")
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { app.error = "Could not save the file. Check available space or choose another destination." }
            finally {
                writing = false
                if (!complete && !resolver.removeIncomplete(uri)) app.error = "Export interrupted. Remove the incomplete file before trying again."
            }
        }
    }
    Action(if (writing) "Writing…" else label, enabled && !writing) {
        writing = true
        scope.launch {
            try {
                pending = withContext(Dispatchers.IO) { bytes().also { require(it.isNotEmpty()) } }
                launcher.launch(filename)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                pending = null
                writing = false
                app.error = "Could not prepare this export. Check your details and try again."
            }
        }
    }
}

@Composable fun TransferScreen(app: App) {
    val data = app.data
    if (app.route.title == "Import MyFitnessPal") {
        ImportScreen(app)
        return
    }
    var password by remember { mutableStateOf("") }
    var staged by remember { mutableStateOf<Diary?>(null) }
    var reading by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    val launcher = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val phrase = password
            if (phrase.isBlank()) {
                app.error = "Enter your passphrase and choose the backup again."
                return@launch
            }
            reading = true; staged = null
            try {
                val diary = withContext(Dispatchers.IO) {
                    val bytes = requireNotNull(resolver.openInputStream(uri)).use { it.bounded() }
                    restore(bytes, phrase)
                }
                if (password == phrase) staged = diary
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { app.error = "Could not read file. Check the format, size (32 MB maximum) and password. Nothing was changed." }
            finally { reading = false }
        }
    }
    Page {
        Text("${data.entries.size} diary entries · ${data.foods.size} saved foods · ${data.readings.size} readings")
        Hint("Backups include your profile and history. Use a unique passphrase of at least 10 characters. It cannot be recovered.")
        Field("Backup passphrase",password,secret = true) { password = it; staged = null }
        val phrase = password
        val valid = phrase.length >= 10 && phrase.isNotBlank()
        if (data.started) Download(app,"Save encrypted backup","plateit.plateit","application/octet-stream",valid) {
            backup(data, phrase).also { check(restore(it, phrase) == data) }
        }
        Action("Choose backup to restore",valid && !reading) { launcher.launch(arrayOf("*/*")) }
        staged?.let { diary ->
            Heading("Replace local data?"); Hint("${diary.entries.size} entries · ${diary.foods.size} foods · ${diary.readings.size} readings · ${diary.goals.size} goals. Current diary will become the recovery copy.")
            Action("Replace diary") { app.save(diary,"Backup restored",true) { app.home(if (diary.started) "Today" else "Welcome") } }
            TextButton({ staged = null }) { Text("Cancel") }
        }
        if (app.rollback) Item("Recover previous diary") { confirm = true }
        if (data.started) { Hint("CSV contains unencrypted food history. It is not a backup."); Download(app,"Export food CSV","plateit.csv","text/csv") { csv(data) } }
        Item("Import MyFitnessPal") { app.open("Import MyFitnessPal") }
    }
    if (confirm) Confirm("Replace with previous diary?", "The current diary will become the recovery copy.", { confirm = false }) {
        app.restorePrevious()
        confirm = false
    }
}
