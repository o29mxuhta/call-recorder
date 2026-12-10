package io.github.joroizin.callrecorder.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

enum class CallKind { PHONE, VOIP }

enum class Direction { INCOMING, OUTGOING, UNKNOWN }

/** Where the audio of a recording came from. */
enum class Source {
    /** The microphone, through the accessibility service. */
    MIC,

    /** The call audio itself, through Shizuku. */
    DIRECT,
}

/**
 * A recording's audio, wherever it lives: the app's private storage or a document in the folder
 * the user chose. The system folder picker grants access to that folder (a persisted permission
 * on its tree URI), so no storage permission is needed for either.
 */
sealed interface RecordingFile {
    /** File name shown to the user and suggested when a copy is saved. */
    val displayName: String

    fun openInput(): InputStream?

    fun delete(): Boolean

    /** Renames the underlying file; returns the new store reference, or null when it failed. */
    fun renameTo(newName: String): String?

    /** A URI another app can be granted read access to. */
    fun shareUri(): Uri

    fun openForPlayback(): ParcelFileDescriptor?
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
 * Recordings live in app-private internal storage (filesDir/recordings) until the user picks a
 * folder; from then on new recordings are written into it through the persisted folder-picker
 * grant. The database's "file" column is a plain file name for private storage and a document
 * URI for a chosen folder. Direct references still work after switching folders because the
 * old grant is retained; only legacy plain names need a search.
 */
class RecordingStore(
    private val context: Context,
    private val chosenTree: () -> String?,
    private val pastTrees: () -> Set<String>,
    private val storageWorker: Executor,
) {
    /** Capture always starts here, so a slow document provider cannot delay the microphone. */
    private val internalDir: File = File(context.filesDir, "recordings").apply { mkdirs() }

    /** A private file in internal storage. */
    private inner class InternalFile(private val file: File) : RecordingFile {
        override val displayName: String get() = file.name
        override fun openInput(): InputStream? = runCatching { file.inputStream() }.getOrNull()
        override fun delete(): Boolean = !file.exists() || file.delete()
        override fun renameTo(newName: String): String? =
            if (file.renameTo(File(file.parentFile, newName))) newName else null
        override fun shareUri(): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        override fun openForPlayback(): ParcelFileDescriptor =
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    /** A document in a folder the user picked, read and written through the folder's grant. */
    private inner class SafDoc(private val doc: Uri) : RecordingFile {
        private fun queryColumn(column: String): String? = runCatching {
            context.contentResolver.query(doc, arrayOf(column), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()

        override val displayName: String
            get() = queryColumn(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                ?: doc.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')
                ?: "recording.m4a"
        override fun openInput(): InputStream? =
            runCatching { context.contentResolver.openInputStream(doc) }.getOrNull()
        override fun delete(): Boolean = runCatching {
            DocumentsContract.deleteDocument(context.contentResolver, doc)
        }.getOrDefault(false)
        override fun renameTo(newName: String): String? = runCatching {
            DocumentsContract.renameDocument(context.contentResolver, doc, newName)?.toString()
        }.getOrNull()
        override fun shareUri(): Uri = doc
        override fun openForPlayback(): ParcelFileDescriptor? = context.contentResolver.openFileDescriptor(doc, "r")
    }

    /** Resolve legacy plain-name rows on a worker, never during composition. */
    private fun locate(ref: String): RecordingFile? = locateRecording(
        reference = ref,
        privateFile = { name -> File(internalDir, name).takeIf { it.isFile }?.let(::InternalFile) },
        document = { SafDoc(Uri.parse(it)) },
        chosenTree = chosenTree(),
        pastTrees = pastTrees(),
        findInTree = { tree, name -> findInTree(Uri.parse(tree), name)?.let(::SafDoc) },
    )

    private fun findInTree(tree: Uri, name: String): Uri? = runCatching {
        val children =
            DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        context.contentResolver.query(
            children,
            arrayOf(
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            ),
            null,
            null,
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(0) == name) {
                    return@runCatching DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(1))
                }
            }
            null
        }
    }.getOrNull()

    private val listLock = Any()
    private val db = Db(context.applicationContext)
    private val _recordings = MutableStateFlow<List<Recording>>(emptyList())
    val recordings: StateFlow<List<Recording>> = _recordings

    // Snapshot before the service can start a new capture. Actual cleanup runs on a worker.
    private val staleAtStartup = unfinishedIds()
    private val recordingTargets = ConcurrentHashMap<Long, String>()

    init {
        reload()
    }

    fun fileOf(recording: Recording): RecordingFile? = fileName(recording.id)?.let(::locate)

    /** Failed and discarded takes from this process only have private files. */
    fun discardCapture(id: Long) {
        recordingTargets.remove(id)
        val ref = fileName(id) ?: return
        if (!ref.startsWith("content://") && InternalFile(File(internalDir, ref)).delete()) {
            db.writableDatabase.delete(TABLE, "id = ?", arrayOf(id.toString()))
        }
    }

    /** Reserves only a private file. This never waits for the document provider or store lock. */
    fun begin(startedAt: Long, kind: CallKind, source: Source = Source.MIC): Pair<Long, File> {
        val base = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date(startedAt))
        val name = reserveRecordingName(base) { File(internalDir, it).createNewFile() }
        val file = File(internalDir, name)
        val tree = chosenTree()
        val id = try {
            insert(name, startedAt, kind, source)
        } catch (e: Exception) {
            file.delete()
            throw e
        }
        tree?.let { recordingTargets[id] = it }
        return id to file
    }

    /** Copy a completed capture and make its URI authoritative only after the copy succeeds. */
    private fun saveToTree(id: Long, tree: Uri, local: File) {
        val resolver = context.contentResolver
        var created: Uri? = null
        try {
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val doc = DocumentsContract.createDocument(resolver, parent, "audio/mp4", local.name)
                ?: error("provider could not create a recording")
            created = doc
            val output = resolver.openOutputStream(doc, "wt") ?: error("provider could not open the recording")
            output.use { out -> local.inputStream().use { it.copyTo(out) } }
            check(db.writableDatabase.update(TABLE, ContentValues().apply { put("file", doc.toString()) },
                "id = ?", arrayOf(id.toString())) == 1) { "recording row is missing" }
        } catch (_: Exception) {
            created?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
            DiagLog.log("could not save to the chosen recordings folder; kept the recording in private storage")
            return
        }
        if (!local.delete()) DiagLog.log("could not remove the private copy after saving to the chosen folder")
    }

    private fun insert(file: String, startedAt: Long, kind: CallKind, source: Source): Long =
        db.writableDatabase.insertOrThrow(TABLE, null, ContentValues().apply {
            put("file", file)
            put("started_at", startedAt)
            put("duration_ms", 0)
            put("kind", kind.name)
            put("direction", Direction.UNKNOWN.name)
            put("in_progress", 1)
            put("silenced", 0)
            put("source", source.name)
        })

    fun finish(id: Long, durationMs: Long, silencedPercent: Int) {
        db.writableDatabase.update(TABLE, ContentValues().apply {
            put("duration_ms", durationMs)
            put("silenced", silencedPercent)
            put("in_progress", 0)
        }, "id = ?", arrayOf(id.toString()))
        val tree = recordingTargets.remove(id)
        if (tree != null) storageWorker.execute { moveFinishedRecording(id, Uri.parse(tree)) }
        reload()
    }

    @Synchronized
    private fun moveFinishedRecording(id: Long, tree: Uri) {
        val ref = fileName(id) ?: return
        if (ref.startsWith("content://")) return
        val local = File(internalDir, ref)
        if (local.length() > 0) saveToTree(id, tree, local)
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
        val from = if (label.isNotEmpty()) locate(current) else null
        if (from != null) {
            val renamed = from.displayName.removeSuffix(".m4a") + "_$label.m4a"
            val newRef = from.renameTo(renamed)
            if (newRef != null) values.put("file", newRef)
        }
        db.writableDatabase.update(TABLE, values, "id = ?", arrayOf(id.toString()))
        reload()
    }

    @Synchronized
    fun delete(id: Long): Boolean {
        val deleted = deleteRow(id)
        if (deleted) reload()
        return deleted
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
        val deleted = expired.count(::deleteRow)
        if (deleted > 0) reload()
        return deleted
    }

    private fun deleteRow(id: Long): Boolean {
        val ref = fileName(id) ?: return true
        val file = locate(ref)
        if ((file != null && !file.delete()) || (file == null && !deleteMissingPrivate(ref))) {
            DiagLog.log("could not delete recording $id; kept its entry")
            return false
        }
        db.writableDatabase.delete(TABLE, "id = ?", arrayOf(id.toString()))
        return true
    }

    // A missing legacy reference may still exist in an inaccessible chosen folder. Keep its
    // row rather than guessing. With no selected or previous folders, only private storage applies.
    private fun deleteMissingPrivate(ref: String): Boolean =
        !ref.startsWith("content://") && chosenTree() == null && pastTrees().isEmpty()

    @Synchronized
    fun removeUnfinished() {
        if (staleAtStartup.count(::deleteRow) > 0) reload()
    }

    private fun unfinishedIds(): List<Long> =
        db.readableDatabase.rawQuery("SELECT id FROM $TABLE WHERE in_progress = 1", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getLong(0)) }
        }

    private fun fileName(id: Long): String? =
        db.readableDatabase.rawQuery("SELECT file FROM $TABLE WHERE id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    private fun reload() = synchronized(listLock) {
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
    }
}
