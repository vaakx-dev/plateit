package plateit

import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CodingErrorAction
import java.security.SecureRandom
import java.util.zip.*
import javax.crypto.*
import javax.crypto.spec.*

private const val FILE_LIMIT = 32 * 1024 * 1024
private const val DIARY_LIMIT = 128 * 1024 * 1024
private val legacySignature = "plateit-1\n".toByteArray()
private val signature = "plateit-2\n".toByteArray()

private fun cipher(mode: Int, password: String, salt: ByteArray, nonce: ByteArray, header: ByteArray): Cipher {
    val spec = PBEKeySpec(password.toCharArray(), salt, 600000, 256)
    val key = try {
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    } finally { spec.clearPassword() }
    return try {
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(header)
        }
    } finally { key.fill(0) }
}

private class CompressedDiary : ByteArrayOutputStream() {
    fun encrypt(header: ByteArray, cipher: Cipher): ByteArray {
        expandedSize(buf, count)
        val size = header.size + cipher.getOutputSize(count)
        require(size <= FILE_LIMIT)
        val output = header.copyOf(size)
        check(cipher.doFinal(buf, 0, count, output, header.size) == size - header.size)
        return output
    }
}

fun backup(data: Diary, password: String): ByteArray {
    require(password.length >= 10 && password.isNotBlank())
    data.checked()
    val compressed = CompressedDiary()
    val gzip = GZIPOutputStream(compressed)
    gzip.bufferedWriter().use { json.toJson(data, it) }
    val random = SecureRandom()
    val salt = ByteArray(16).also(random::nextBytes)
    val nonce = ByteArray(12).also(random::nextBytes)
    val header = signature + salt + nonce
    return compressed.encrypt(header, cipher(Cipher.ENCRYPT_MODE, password, salt, nonce, signature))
}

private fun expandedSize(gzip: ByteArray, length: Int = gzip.size): Int {
    val size = ByteBuffer.wrap(gzip, length - 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
    require(size in 1..DIARY_LIMIT)
    return size
}

private class LimitedInput(source: InputStream, private var remaining: Int) : FilterInputStream(source) {
    override fun read(): Int = super.read().also { if (it != -1) require(--remaining >= 0) }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = super.read(buffer, offset, length).also {
        if (it > 0) { remaining -= it; require(remaining >= 0) }
    }
}

fun restore(bytes: ByteArray, password: String): Diary {
    require(bytes.size in (signature.size + 16 + 12 + 16)..FILE_LIMIT)
    val input = DataInputStream(bytes.inputStream())
    val header = ByteArray(signature.size).also(input::readFully)
    val legacy = header.contentEquals(legacySignature)
    require(legacy || header.contentEquals(signature))
    val salt = ByteArray(16).also(input::readFully)
    val nonce = ByteArray(12).also(input::readFully)
    val body = cipher(Cipher.DECRYPT_MODE, password, salt, nonce, header).doFinal(bytes, bytes.size - input.available(), input.available())
    return decodeDiary {
        val source = if (legacy) body.inputStream() else LimitedInput(GZIPInputStream(body.inputStream()), expandedSize(body))
        InputStreamReader(source, Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)).buffered()
    }
}

fun csv(data: Diary): ByteArray = buildString {
    fun row(values: List<String>) {
        append(values.joinToString(",") { value ->
            val first = value.trimStart { it.isWhitespace() || it == '\uFEFF' }.firstOrNull()
            val safe = if (first != null && first in "=+-@") "'$value" else value
            "\"${safe.replace("\"", "\"\"")}\""
        })
        append("\r\n")
    }
    val metrics = buildSet {
        add("kcal")
        addAll(units.keys)
        data.entries.forEach { addAll(it.food.nutrients.keys) }
    }
    row(listOf("date", "meal", "name", "servings", "definition", "planned", "source") + metrics.map { key ->
        units[key]?.let { "$key ($it)" } ?: key
    })
    for (entry in data.entries) {
        val totals = entry.nutrients
        row(listOf(entry.date, entry.meal, entry.food.name, entry.amount.toString(), entry.food.serving,
            entry.planned.toString(), entry.food.source) + metrics.map { totals[it]?.toString().orEmpty() })
    }
}.toByteArray()

fun InputStream.bounded(limit: Int = FILE_LIMIT): ByteArray {
    val bytes = ByteArrayOutputStream()
    LimitedInput(this, limit).copyTo(bytes)
    return bytes.toByteArray()
}

private fun zipCount(input: ByteArray): Int {
    val bytes = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN)
    for (end in input.size - 22 downTo maxOf(0, input.size - 22 - 65535)) {
        if (bytes.getInt(end) != 0x06054b50 || end + 22 + (bytes.getShort(end + 20).toInt() and 65535) != input.size) continue
        val locator = end - 20
        val zip64 = locator >= 0 && bytes.getInt(locator) == 0x07064b50
        val directoryEnd = if (zip64) {
            require(bytes.getInt(locator + 4) == 0 && bytes.getInt(locator + 16) == 1)
            val offset = bytes.getLong(locator + 8)
            require(offset in 0L..(locator - 56).toLong())
            val index = offset.toInt()
            require(bytes.getInt(index) == 0x06064b50 && bytes.getLong(index + 4) == locator - offset - 12)
            index
        } else end
        val count = if (zip64) bytes.getLong(directoryEnd + 32) else bytes.getShort(end + 10).toLong()
        val localCount = if (zip64) bytes.getLong(directoryEnd + 24) else bytes.getShort(end + 8).toLong()
        val size = if (zip64) bytes.getLong(directoryEnd + 40) else bytes.getInt(end + 12).toLong()
        val start = if (zip64) bytes.getLong(directoryEnd + 48) else bytes.getInt(end + 16).toLong()
        require(count in 1L..100 && localCount == count)
        require(start in 0L until directoryEnd.toLong() && size == directoryEnd - start && bytes.getInt(start.toInt()) == 0x02014b50)
        return count.toInt()
    }
    error("Incomplete ZIP directory")
}

fun documents(input: ByteArray): List<String> {
    require(input.size <= FILE_LIMIT)
    if (input.size < 2 || input[0] != 80.toByte() || input[1] != 75.toByte()) return listOf(input.decodeToString(throwOnInvalidSequence = true))
    val files = mutableListOf<String>()
    val expected = zipCount(input)
    var remaining = FILE_LIMIT
    ZipInputStream(input.inputStream()).use { zip ->
        repeat(expected) {
            val entry = requireNotNull(zip.nextEntry)
            val body = zip.bounded(remaining)
            remaining -= body.size
            val path = entry.name.replace('\\', '/').split('/')
            if (!entry.isDirectory && "__MACOSX" !in path && !path.last().startsWith("._") && path.last().endsWith(".csv", true)) {
                files += body.decodeToString(throwOnInvalidSequence = true)
            }
        }
        require(zip.nextEntry == null)
    }
    require(files.isNotEmpty())
    return files
}
