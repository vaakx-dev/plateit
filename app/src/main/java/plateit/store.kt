package plateit

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.ByteArrayOutputStream

private const val CHUNK_BYTES = 256 * 1024

private data class Manifest(val header: Diary, val foods: Int, val entries: Int, val readings: Int)

private fun Diary.manifest() = Manifest(
    copy(foods = emptyList(), entries = emptyList(), readings = emptyList()),
    foods.size, entries.size, readings.size
)

private fun SQLiteDatabase.createRecords() = execSQL("""
    CREATE TABLE record (
        slot INTEGER NOT NULL CHECK(slot IN (0,1)),
        section TEXT NOT NULL CHECK(section IN ('header','foods','entries','readings')),
        id TEXT NOT NULL,
        predecessor TEXT NOT NULL,
        part INTEGER NOT NULL CHECK(part >= 0),
        body BLOB NOT NULL CHECK(length(body) BETWEEN 1 AND $CHUNK_BYTES),
        PRIMARY KEY(slot,section,id,part)
    ) WITHOUT ROWID
""")

internal fun <T : Any> updateRecords(
    before: List<T>, after: List<T>, id: (T) -> String,
    remove: (String) -> Unit, write: (String, String, T) -> Unit
) {
    if (before === after) return
    val old = before.indices.associateByTo(HashMap()) { id(before[it]) }
    var previous = ""
    for (row in after) {
        val key = id(row)
        val index = old.remove(key)
        if (index == null) write(key, previous, row)
        else if (before[index] != row || before.getOrNull(index - 1)?.let(id).orEmpty() != previous) {
            remove(key)
            write(key, previous, row)
        }
        previous = key
    }
    old.keys.forEach(remove)
}

private fun SQLiteDatabase.writeDiary(slot: Int, next: Diary, previous: Diary?) {
    compileStatement("INSERT INTO record VALUES(?,?,?,?,?,?)").use { insert ->
        insert.bindLong(1, slot.toLong())
        fun <T : Any> update(section: String, rows: List<T>, old: List<T>?, id: (T) -> String) {
            insert.bindString(2, section)
            updateRecords(old.orEmpty(), rows, id, { key ->
                delete("record", "slot=? AND section=? AND id=?", arrayOf(slot.toString(), section, key))
            }) { key, predecessor, row ->
                val bytes = json.toJson(row).toByteArray()
                insert.bindString(3, key)
                insert.bindString(4, predecessor)
                for (start in bytes.indices step CHUNK_BYTES) {
                    insert.bindLong(5, (start / CHUNK_BYTES).toLong())
                    insert.bindBlob(6, if (bytes.size <= CHUNK_BYTES) bytes else bytes.copyOfRange(start, minOf(start + CHUNK_BYTES, bytes.size)))
                    insert.execute()
                }
            }
        }
        update("header", listOf(next.manifest()), previous?.let { listOf(it.manifest()) }) { "diary" }
        update("foods", next.foods, previous?.foods, Food::id)
        update("entries", next.entries, previous?.entries, Entry::id)
        update("readings", next.readings, previous?.readings, Reading::id)
    }
}

internal fun <T : Any> orderedRecords(rows: Map<String, T>, id: (T) -> String): List<T> {
    val result = ArrayList<T>(rows.size)
    var previous = ""
    repeat(rows.size) {
        val row = rows.getValue(previous)
        result.add(row)
        previous = id(row)
    }
    check(previous !in rows)
    return result
}

private fun <T : Any> SQLiteDatabase.records(slot: Int, section: String, type: Class<T>, id: (T) -> String): List<T> {
    val rows = HashMap<String, T>()
    val sql = "SELECT id,predecessor,part,body FROM record WHERE slot=? AND section=? ORDER BY id,part"
    rawQuery(sql, arrayOf(slot.toString(), section)).use { cursor ->
        var more = cursor.moveToFirst()
        while (more) {
            val key = cursor.getString(0)
            val predecessor = cursor.getString(1)
            var part = 0
            val bytes = ByteArrayOutputStream()
            do {
                check(cursor.getString(1) == predecessor && cursor.getInt(2) == part++)
                bytes.write(cursor.getBlob(3))
                more = cursor.moveToNext()
            } while (more && cursor.getString(0) == key)
            val row = json.fromJson(bytes.toByteArray().decodeToString(throwOnInvalidSequence = true), type)
            check(id(row) == key && rows.put(predecessor, row) == null)
        }
    }
    return orderedRecords(rows, id)
}

private fun SQLiteDatabase.header(slot: Int) = records(slot, "header", Manifest::class.java) { "diary" }.singleOrNull()

private fun SQLiteDatabase.readDiary(slot: Int): Diary? {
    val manifest = header(slot)
    if (manifest == null) {
        check(!rawQuery("SELECT 1 FROM record WHERE slot=? LIMIT 1", arrayOf(slot.toString())).use { it.moveToFirst() })
        return null
    }
    val diary = manifest.header.copy(
        foods = records(slot, "foods", Food::class.java, Food::id),
        entries = records(slot, "entries", Entry::class.java, Entry::id),
        readings = records(slot, "readings", Reading::class.java, Reading::id)
    )
    check(diary.manifest() == manifest)
    return diary.checked()
}

private fun SQLiteDatabase.pagedDiary(slot: Int): Diary? {
    fun <T> read(section: String, type: Class<Array<T>>): List<T> {
        val result = mutableListOf<T>()
        val sql = "SELECT position,part,body FROM page WHERE slot=? AND section=? ORDER BY position,part"
        rawQuery(sql, arrayOf(slot.toString(), section)).use { cursor ->
            var more = cursor.moveToFirst()
            while (more) {
                val start = result.size
                val bytes = ByteArrayOutputStream()
                var part = 0
                do {
                    check(cursor.getInt(0) == start && cursor.getInt(1) == part++)
                    bytes.write(cursor.getBlob(2))
                    more = cursor.moveToNext()
                } while (more && cursor.getInt(0) == start)
                result.addAll(json.fromJson(bytes.toByteArray().decodeToString(throwOnInvalidSequence = true), type))
            }
        }
        return result
    }
    val headers = read("header", Array<Manifest>::class.java)
    if (headers.isEmpty()) {
        check(!rawQuery("SELECT 1 FROM page WHERE slot=? LIMIT 1", arrayOf(slot.toString())).use { it.moveToFirst() })
        return null
    }
    val manifest = headers.single()
    val diary = manifest.header.copy(
        foods = read("foods", Array<Food>::class.java),
        entries = read("entries", Array<Entry>::class.java),
        readings = read("readings", Array<Reading>::class.java)
    )
    check(diary.manifest() == manifest)
    return diary.checked()
}

private fun SQLiteDatabase.legacyDiary(slot: Int): Diary? {
    val bytes = ByteArrayOutputStream()
    val sql = "SELECT substr(CAST(body AS BLOB),?,$CHUNK_BYTES) FROM snapshot WHERE slot=?"
    do {
        val chunk = rawQuery(sql, arrayOf((bytes.size() + 1).toString(), slot.toString())).use {
            if (!it.moveToFirst()) return null
            it.getBlob(0)
        }
        bytes.write(chunk)
    } while (chunk.size == CHUNK_BYTES)
    val body = bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
    return decodeDiary { body.reader() }
}

private fun SQLiteDatabase.revision() = rawQuery("SELECT id FROM operation ORDER BY rowid DESC LIMIT 1", null).use {
    if (it.moveToFirst()) it.getString(0) else null
}

private inline fun <T> SQLiteDatabase.transaction(block: SQLiteDatabase.() -> T): T {
    beginTransaction()
    try {
        val result = block()
        setTransactionSuccessful()
        return result
    } finally { endTransaction() }
}

class Store(context: Context) : SQLiteOpenHelper(context, "diary.db", null, 3) {
    private data class Snapshot(val diary: Diary?, val revision: String?)
    private var current: Snapshot? = null

    override fun onConfigure(db: SQLiteDatabase) {
        if (db.isReadOnly) return
        db.execSQL("PRAGMA synchronous=FULL")
        db.rawQuery("PRAGMA secure_delete=ON", null).use { check(it.moveToFirst() && it.getInt(0) == 1) }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.createRecords()
        db.execSQL("CREATE TABLE operation (id TEXT PRIMARY KEY NOT NULL, created INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        require(oldVersion in 1..2 && newVersion == 3)
        db.createRecords()
        for (slot in 0..1) {
            val diary = (if (oldVersion == 1) db.legacyDiary(slot) else db.pagedDiary(slot)) ?: continue
            db.writeDiary(slot, diary, null)
            check(db.readDiary(slot) == diary)
        }
        db.execSQL(if (oldVersion == 1) "DROP TABLE snapshot" else "DROP TABLE page")
    }

    @Synchronized fun load(slot: Int = 0): Diary? {
        require(slot in 0..1)
        val db = readableDatabase
        val revision = db.revision()
        val snapshot = Snapshot(db.readDiary(slot), revision)
        check(db.revision() == revision)
        if (slot == 0) current = snapshot
        return snapshot.diary
    }

    @Synchronized fun hasRollback(): Boolean = try {
        readableDatabase.header(1)?.header?.checked()?.started == true
    } catch (_: Exception) { false }

    @Synchronized override fun close() {
        super.close()
        current = null
    }

    @Synchronized fun erase() {
        writableDatabase.transaction {
            delete("record", null, null)
            delete("operation", null, null)
        }
        current = Snapshot(null, null)
    }

    @Synchronized fun save(operation: String, diary: Diary, replacement: Boolean) {
        require(operation.isNotBlank())
        diary.checked()
        writableDatabase.transaction {
            val latest = revision()
            if (operation == latest) {
                check(readDiary(0) == diary)
                return@transaction
            }
            var corruptPrimary = false
            val snapshot = current ?: try {
                Snapshot(readDiary(0), latest)
            } catch (e: Exception) {
                if (!replacement) throw e
                corruptPrimary = true
                Snapshot(null, latest)
            }
            check(latest == snapshot.revision)
            execSQL("INSERT INTO operation VALUES(?,?)", arrayOf<Any>(operation, System.currentTimeMillis()))
            if (corruptPrimary) {
                delete("record", "slot=0", null)
            } else if (replacement && snapshot.diary?.started == true) {
                delete("record", "slot=1", null)
                execSQL("INSERT INTO record SELECT 1,section,id,predecessor,part,body FROM record WHERE slot=0")
            }
            writeDiary(0, diary, snapshot.diary)
            if (replacement) check(readDiary(0) == diary)
        }
        current = Snapshot(diary, operation)
    }
}
