package plateit

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.security.MessageDigest

private val releaseHosts = setOf(
    "github.com", "api.github.com", "objects.githubusercontent.com",
    "release-assets.githubusercontent.com", "github-releases.githubusercontent.com"
)

internal fun trustedUpdateUrl(address: String, from: URI? = null): URI? = try {
    val uri = URI(address)
    (from?.resolve(uri) ?: uri).takeIf {
        it.scheme.equals("https", true) && it.host?.lowercase() in releaseHosts && it.port == -1 && it.rawUserInfo == null
    }
} catch (_: URISyntaxException) { null }

private inline fun <T> request(address: String, read: (InputStream, Long) -> T): T {
    var uri = trustedUpdateUrl(address) ?: throw IOException()
    repeat(6) {
        val connection = uri.toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("User-Agent", "plateit")
            when (connection.responseCode) {
                200 -> return connection.inputStream.use { read(it, connection.contentLengthLong) }
                301, 302, 303, 307, 308 -> {
                    val location = connection.getHeaderField("Location") ?: throw IOException()
                    uri = trustedUpdateUrl(location, uri) ?: throw IOException()
                }
                404 -> throw FileNotFoundException()
                else -> throw IOException()
            }
        } finally { connection.disconnect() }
    }
    throw IOException()
}

private fun metadata(address: String) = request(address) { input, _ ->
    val reader = input.bufferedReader()
    val text = StringBuilder()
    val buffer = CharArray(8192)
    while (true) {
        val count = reader.read(buffer)
        if (count == -1) break
        if (text.length + count > 1024 * 1024) throw IOException()
        text.append(buffer, 0, count)
    }
    text.toString()
}

internal fun fetchRelease(channel: UpdateChannel) = try {
    metadata("https://api.github.com/repos/vaakx-dev/plateit/releases/${channel.path}")
} catch (_: FileNotFoundException) { null }

private val checksumLine = Regex("""([a-fA-F0-9]{64})\s+\*?(\S+)""")

internal fun expectedChecksum(checksums: String, filename: String): String = checksums.lineSequence()
    .mapNotNull { checksumLine.matchEntire(it.trim()) }
    .singleOrNull { it.groupValues[2] == filename }?.groupValues?.get(1) ?: throw IOException()

internal suspend fun saveVerified(
    input: InputStream, size: Long, target: File, expected: String, progress: suspend (Int) -> Unit
) {
    val partial = File(target.parentFile, "${target.name}.part")
    try {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var received = 0L
        var reported = 0
        partial.outputStream().use { output ->
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
                digest.update(buffer, 0, count)
                received += count
                if (size <= 0) continue
                val percent = (received * 100 / size).coerceAtMost(100).toInt()
                if (reported == percent) continue
                progress(percent)
                reported = percent
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (!expected.equals(actual, true) || !partial.renameTo(target)) throw IOException()
    } finally { partial.delete() }
}

internal suspend fun fetchApk(download: UpdateDownload, folder: File, progress: suspend (Int) -> Unit): File {
    folder.deleteRecursively()
    val expected = expectedChecksum(metadata(download.checksums), download.apk.name)
    if (!folder.mkdirs()) throw IOException()
    val file = File(folder, download.apk.name)
    return request(download.apk.url) { input, size ->
        saveVerified(input, size, file, expected, progress)
        file
    }
}
