package io.github.joroizin.callrecorder.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Environment
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class CallKind { PHONE, VOIP }

enum class Direction { INCOMING, OUTGOING, UNKNOWN }

/** Where the audio of a recording came from. */
enum class Source {
    /** The microphone, through the accessibility service. */
    MIC,

    /** The call audio itself, through Shizuku. */
    DIRECT,
}

data class Recording(
    val id: Long,
    val fileName: String,
    val startedAt: Long,
    val durationMs: Long,
    val kind: CallKind,
    val direction: Direction,
    val number: String?,
    val name: String?,
    val sizeBytes: Long,
    /** Share of the recording during which Android reported our capture as silenced. */
    val silencedPercent: Int,
    val source: Source = Source.MIC,
) {
    val title: String
        get() = name?.takeIf { it.isNotBlank() }
            ?: number?.takeIf { it.isNotBlank() }
            ?: if (kind == CallKind.VOIP) "Internet call" else "Unknown number"
}

/**
 * Recordings live in app-private internal storage (filesDir/recordings); nothing else on the
 * device can read them unless the user explicitly shares or exports one.
 */
class RecordingStore(context: Context, private val customDir: () -> String? = { null }) {
    /** Private storage: where recordings go until a folder is chosen, and where older ones stay. */
    private val internalDir: File = File(context.filesDir, "recordings").apply { mkdirs() }

    /**
     * Where new recordings are written: the folder the user chose when all-files access is
     * granted and the folder is usable, otherwise private storage.
     */
    val dir: File
        get() {
            val path = customDir()
            if (path != null && Environment.isExternalStorageManager()) {
                val d = File(path)
                if ((d.isDirectory || d.mkdirs()) && d.canWrite()) return d
            }
            return internalDir
        }

    /** Finds a recording's file, whichever folder it was saved in. */
    private fun locate(name: String): File {
        val current = File(dir, name)
        if (current.exists()) return current
        val old = File(internalDir, name)
        if (old.exists()) return old
        val chosen = customDir()?.let { File(it, name) }
        return if (chosen != null && chosen.exists()) chosen else current
    }

    private val db = Db(context.applicationContext)
    private val _recordings = MutableStateFlow<List<Recording>>(emptyList())
    val recordings: StateFlow<List<Recording>> = _recordings

    init {
        db.writableDatabase // runs any pending schema change before the first query
        reload()
    }

    fun fileOf(recording: Recording) = locate(recording.fileName)

    /** Reserves a row and a file for a recording that is about to start. */
    @Synchronized
    fun begin(startedAt: Long, kind: CallKind, source: Source = Source.MIC): Pair<Long, File> {
        val base = FILE_STAMP.format(Date(startedAt))
        val target = dir
        var name = "$base.m4a"
        var n = 2
        while (File(target, name).exists() || File(internalDir, name).exists()) name = "${base}_${n++}.m4a"
        val id = db.writableDatabase.insertOrThrow(TABLE, null, ContentValues().apply {
            put("file", name)
            put("started_at", startedAt)
            put("duration_ms", 0)
            put("kind", kind.name)
            put("direction", Direction.UNKNOWN.name)
            put("in_progress", 1)
            put("silenced", 0)
            put("source", source.name)
        })
        return id to File(target, name)
    }

    @Synchronized
    fun finish(id: Long, durationMs: Long, silencedPercent: Int) {
        db.writableDatabase.update(TABLE, ContentValues().apply {
            put("duration_ms", durationMs)
            put("silenced", silencedPercent)
            put("in_progress", 0)
        }, "id = ?", arrayOf(id.toString()))
        reload()
    }

    /** Attaches caller details and renames the file so shared copies carry a readable name. */
    @Synchronized
    fun setCallInfo(id: Long, direction: Direction, number: String?, name: String?) {
        val current = fileName(id) ?: return
        val values = ContentValues().apply {
            put("direction", direction.name)
            put("number", number)
            put("name", name)
        }
        val label = sanitize(name ?: number)
        if (label.isNotEmpty()) {
            val renamed = current.removeSuffix(".m4a") + "_$label.m4a"
            val from = locate(current)
            if (from.renameTo(File(from.parentFile, renamed))) values.put("file", renamed)
        }
        db.writableDatabase.update(TABLE, values, "id = ?", arrayOf(id.toString()))
        reload()
    }

    @Synchronized
    fun delete(id: Long) {
        deleteRow(id)
        reload()
    }

    /** Deletes every finished recording that started before [cutoff]; returns how many. */
    @Synchronized
    fun deleteOlderThan(cutoff: Long): Int {
        val expired = ArrayList<Long>()
        db.readableDatabase.rawQuery(
            "SELECT id FROM $TABLE WHERE in_progress = 0 AND started_at < ?",
            arrayOf(cutoff.toString()),
        ).use { c ->
            while (c.moveToNext()) expired += c.getLong(0)
        }
        if (expired.isEmpty()) return 0
        expired.forEach { deleteRow(it) }
        reload()
        return expired.size
    }

    private fun deleteRow(id: Long) {
        fileName(id)?.let { locate(it).delete() }
        db.writableDatabase.delete(TABLE, "id = ?", arrayOf(id.toString()))
    }

    @Synchronized
    fun removeUnfinished() {
        val stale = ArrayList<Long>()
        db.readableDatabase.rawQuery("SELECT id FROM $TABLE WHERE in_progress = 1", null).use { c ->
            while (c.moveToNext()) stale += c.getLong(0)
        }
        stale.forEach { delete(it) }
    }

    private fun fileName(id: Long): String? =
        db.readableDatabase.rawQuery("SELECT file FROM $TABLE WHERE id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    private fun reload() {
        val list = ArrayList<Recording>()
        db.readableDatabase.rawQuery(
            "SELECT id, file, started_at, duration_ms, kind, direction, number, name, silenced, source " +
                "FROM $TABLE WHERE in_progress = 0 ORDER BY started_at DESC",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val file = c.getString(1)
                list += Recording(
                    id = c.getLong(0),
                    fileName = file,
                    startedAt = c.getLong(2),
                    durationMs = c.getLong(3),
                    kind = runCatching { CallKind.valueOf(c.getString(4)) }.getOrDefault(CallKind.PHONE),
                    direction = runCatching { Direction.valueOf(c.getString(5)) }.getOrDefault(Direction.UNKNOWN),
                    number = c.getString(6),
                    name = c.getString(7),
                    sizeBytes = locate(file).length(),
                    silencedPercent = c.getInt(8),
                    source = runCatching { Source.valueOf(c.getString(9)) }.getOrDefault(Source.MIC),
                )
            }
        }
        _recordings.value = list
    }

    private fun sanitize(label: String?): String =
        label.orEmpty()
            .map { if (it.isLetterOrDigit() || it in " +-.") it else '_' }
            .joinToString("")
            .trim()
            .take(40)

    private class Db(context: Context) : SQLiteOpenHelper(context, "recordings.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE $TABLE (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "file TEXT NOT NULL, " +
                    "started_at INTEGER NOT NULL, " +
                    "duration_ms INTEGER NOT NULL, " +
                    "kind TEXT NOT NULL, " +
                    "direction TEXT NOT NULL, " +
                    "number TEXT, " +
                    "name TEXT, " +
                    "silenced INTEGER NOT NULL, " +
                    "in_progress INTEGER NOT NULL, " +
                    "source TEXT NOT NULL DEFAULT 'MIC')"
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

        /**
         * The "source" column arrived after 1.1. It is added here instead of through a version
         * bump so that an older build can still open the database (SQLite refuses to open a
         * database with a higher version, and the old code simply ignores the extra column).
         */
        override fun onOpen(db: SQLiteDatabase) {
            if (db.isReadOnly) return
            val hasSource = db.rawQuery("PRAGMA table_info($TABLE)", null).use { c ->
                val name = c.getColumnIndexOrThrow("name")
                generateSequence { if (c.moveToNext()) c.getString(name) else null }.any { it == "source" }
            }
            if (!hasSource) db.execSQL("ALTER TABLE $TABLE ADD COLUMN source TEXT NOT NULL DEFAULT 'MIC'")
        }
    }

    private companion object {
        const val TABLE = "recordings"
        val FILE_STAMP = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US)
    }
}
