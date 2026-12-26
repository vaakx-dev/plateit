package plateit

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle

internal enum class UpdateChannel(val path: String) { Release("latest"), Dev("tags/dev") }

internal fun updateDue(lastCheck: Long, now: Long) =
    lastCheck <= 0 || now < lastCheck || now - lastCheck >= 12 * 60 * 60 * 1000L

private val versionPattern = Regex("""(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-dev\.(\d{12}))?""")
private val devTime = DateTimeFormatter.ofPattern("uuuuMMddHHmm").withResolverStyle(ResolverStyle.STRICT)

internal class UpdateVersion(val name: String, val major: Int, val minor: Int, val patch: Int, val dev: LocalDateTime?) {
    fun newerThan(installed: UpdateVersion, channel: UpdateChannel): Boolean {
        if ((dev != null) != (channel == UpdateChannel.Dev)) return false
        val base = compareValuesBy(this, installed, { it.major }, { it.minor }, { it.patch })
        if (base != 0) return base > 0
        if (dev == null) return installed.dev != null
        return installed.dev == null || dev > installed.dev
    }
}

internal fun updateVersion(text: String): UpdateVersion? {
    val name = text.trim().removePrefix("v")
    val (major, minor, patch, time) = versionPattern.matchEntire(name)?.destructured ?: return null
    val dev = try {
        if (time.isEmpty()) null else LocalDateTime.parse(time, devTime)
    } catch (_: DateTimeParseException) { return null }
    return UpdateVersion(name, major.toIntOrNull() ?: return null, minor.toIntOrNull() ?: return null, patch.toIntOrNull() ?: return null, dev)
}

internal data class UpdateAsset(val name: String, val url: String)
internal data class UpdateDownload(val apk: UpdateAsset, val checksums: String)
internal data class UpdateRelease(val version: String, val available: Boolean, val download: UpdateDownload?, val notes: String?)

private val apkFile = Regex("[A-Za-z0-9][A-Za-z0-9._+-]*\\.apk", RegexOption.IGNORE_CASE)
private val abi = Regex("""(?:^|[._-])(arm64-v8a|armeabi-v7a|armeabi|x86_64|x86|riscv64|mips64|mips|universal)(?=[._-])""")

internal fun selectApk(assets: List<UpdateAsset>, abis: List<String>, debug: Boolean): UpdateAsset? {
    val candidates = assets.filter { asset ->
        val parts = asset.name.lowercase().split('-', '_', '.')
        apkFile.matches(asset.name) && "unsigned" !in parts && ("debug" in parts) == debug
    }.groupBy { abi.find(it.name.lowercase())?.groupValues?.get(1) }
    for (target in abis + "universal" + null) {
        val options = candidates[target] ?: continue
        options.singleOrNull()?.let { return it }
        options.singleOrNull { it.name.contains("-release", ignoreCase = true) }?.let { return it }
    }
    return null
}

private fun JsonObject.text(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()

internal fun readRelease(
    metadata: String, channel: UpdateChannel, installed: String, installedCode: Int, abis: List<String>, debug: Boolean
): UpdateRelease {
    val release = JsonParser.parseString(metadata).asJsonObject
    val tag = release.text("tag_name")
    val lines = release.text("body").lines().map(String::trim)
    val versionLine = lines.firstOrNull { it.startsWith("Version:") }
    val version = if (channel == UpdateChannel.Dev) versionLine?.substringAfter(':') ?: tag else tag
    val remote = requireNotNull(updateVersion(version))
    val code = lines.firstOrNull { it.startsWith("Version code:") }?.substringAfter(':')?.trim()?.toIntOrNull()
    val available = remote.newerThan(requireNotNull(updateVersion(installed)), channel) && (code == null || code >= installedCode)
    val assets = release.getAsJsonArray("assets")?.map { element ->
        val asset = element.asJsonObject
        UpdateAsset(asset.text("name"), asset.text("browser_download_url"))
    }.orEmpty().filter { trustedUpdateUrl(it.url) != null }
    val checksums = assets.singleOrNull { it.name == "checksums.txt" }
    val apk = if (available) selectApk(assets, abis, debug) else null
    val download = if (apk != null && checksums != null) UpdateDownload(apk, checksums.url) else null
    val notes = release.text("html_url").takeIf { url ->
        trustedUpdateUrl(url) != null && lines.any { it.isNotBlank() && it != versionLine && !it.startsWith("Version code:") }
    }
    return UpdateRelease(remote.name, available, download, notes)
}

private sealed interface UpdateStatus {
    data object Idle : UpdateStatus
    data object Checking : UpdateStatus
    data object Failed : UpdateStatus
    data class Checked(val release: UpdateRelease?) : UpdateStatus
    data class Downloading(val percent: Int) : UpdateStatus
}

internal class Updates(private val context: Context, private val scope: CoroutineScope, private val message: (String) -> Unit) {
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private var status by mutableStateOf<UpdateStatus>(UpdateStatus.Idle)
    private var dismissed by mutableStateOf(false)
    private var checking: Job? = null
    private val savedChannel = prefs.getString("updateChannel", null)
    var channel by mutableStateOf(UpdateChannel.entries.firstOrNull { it.name.lowercase() == savedChannel } ?: UpdateChannel.Release)
        private set
    var automatic by mutableStateOf(prefs.getBoolean("updateAuto", true))
        private set

    private val release get() = (status as? UpdateStatus.Checked)?.release
    val downloading get() = status is UpdateStatus.Downloading
    val busy get() = downloading || status == UpdateStatus.Checking
    val installable get() = release?.download != null
    val notes get() = release?.notes
    val summary get() = when (val current = status) {
        UpdateStatus.Idle -> "Not checked yet"
        UpdateStatus.Checking -> "Checking…"
        UpdateStatus.Failed -> "Couldn’t check for updates. Try again later."
        is UpdateStatus.Downloading -> "Downloading… ${current.percent}%"
        is UpdateStatus.Checked -> when {
            current.release == null -> "No updates published yet"
            current.release.available -> "Update available: v${current.release.version}"
            else -> "Up to date"
        }
    }
    val banner get() = if (dismissed) null else when (val current = status) {
        is UpdateStatus.Downloading -> "Downloading update… ${current.percent}%"
        is UpdateStatus.Checked -> if (current.release?.available == true) summary else null
        else -> null
    }

    fun dismiss() { dismissed = true }

    fun autoCheck(enabled: Boolean) {
        automatic = enabled
        prefs.edit().putBoolean("updateAuto", enabled).apply()
        if (enabled) checkIfDue()
    }

    fun choose(selected: UpdateChannel) {
        if (selected == channel || downloading) return
        channel = selected
        prefs.edit().putString("updateChannel", selected.name.lowercase()).apply()
        check()
    }

    fun checkIfDue() {
        if (automatic && !busy && updateDue(prefs.getLong("updateLastCheck", 0), System.currentTimeMillis())) check(auto = true)
    }

    fun check(auto: Boolean = false) {
        if (downloading) return
        checking?.cancel()
        val selected = channel
        status = UpdateStatus.Checking
        checking = scope.launch {
            status = try {
                val result = withContext(Dispatchers.IO) {
                    fetchRelease(selected)?.let {
                        readRelease(it, selected, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE,
                            Build.SUPPORTED_ABIS.toList(), BuildConfig.DEBUG)
                    }
                }
                UpdateStatus.Checked(result)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                ensureActive()
                if (auto) UpdateStatus.Idle else UpdateStatus.Failed
            }
            dismissed = false
            prefs.edit().putLong("updateLastCheck", System.currentTimeMillis()).apply()
        }
    }

    fun install() {
        val offer = release ?: return
        val download = offer.download ?: return
        scope.launch {
            try {
                if (!context.packageManager.canRequestPackageInstalls()) {
                    val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    Toast.makeText(context, "Allow plateit to install updates, then tap Install again.", Toast.LENGTH_LONG).show()
                    return@launch
                }
                status = UpdateStatus.Downloading(0)
                val apk = withContext(Dispatchers.IO) {
                    val file = fetchApk(download, File(context.cacheDir, "updates")) { percent ->
                        withContext(Dispatchers.Main) { status = UpdateStatus.Downloading(percent) }
                    }
                    val info = context.packageManager.getPackageArchiveInfo(file.path, 0)
                    if (info == null || info.packageName != context.packageName || info.versionName != offer.version ||
                        PackageInfoCompat.getLongVersionCode(info) < BuildConfig.VERSION_CODE) {
                        file.delete()
                        throw IOException()
                    }
                    file
                }
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
                val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                dismiss()
            } catch (_: ActivityNotFoundException) {
                message("This device can’t open the installer.")
            } catch (_: SecurityException) {
                message("This device doesn’t allow updates from plateit.")
            } catch (_: IOException) {
                message("Couldn’t download or verify the update. Try checking again.")
            } finally {
                status = UpdateStatus.Checked(offer)
            }
        }
    }
}
