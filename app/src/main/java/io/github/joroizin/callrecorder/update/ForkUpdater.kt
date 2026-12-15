package io.github.joroizin.callrecorder.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal class ForkUpdater(private val context: Context) {
    private val pm get() = context.packageManager
    private val installed get() = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    val installedName: String get() = installed.versionName.orEmpty()
    private val directory get() = File(context.cacheDir, "verified-updates")

    suspend fun check(): Candidate? = withContext(Dispatchers.IO) {
        val candidates = mutableListOf<Candidate>()
        for (page in 1..10) {
            val (feed, hasMore) = request(
                "https://api.github.com/repos/$FORK_REPO/releases?per_page=30&page=$page", asset = false,
            ) { input, link -> text(input, MAX_FEED) to link.contains("rel=\"next\"") }
            val cancellation = currentCoroutineContext()
            candidates += readReleasePage(JSONArray(feed)) { url ->
                cancellation.ensureActive()
                request(url, asset = true) { input, _ -> text(input, MAX_MARKER) }
            }
            if (!hasMore) return@withContext selectUpdate(candidates, PackageInfoCompat.getLongVersionCode(installed))
        }
        throw CheckUnavailable() // Don't mistake a partial feed for the complete release channel.
    }

    suspend fun download(candidate: Candidate): File = withContext(Dispatchers.IO) {
        if (signer(installed) != FORK_SIGNER) throw BadUpdate()
        directory.mkdirs()
        // Remove only our own stale APKs; a system installer may still be reading a recent one.
        val stale = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        directory.listFiles()?.filter { it.lastModified() < stale }?.forEach { it.delete() }
        val file = File.createTempFile("recorder-update-", ".apk", directory)
        var keep = false
        try {
            val cancellation = currentCoroutineContext()
            val hash = MessageDigest.getInstance("SHA-256")
            val total = file.outputStream().use { out ->
                request(candidate.url, asset = true) { input, _ ->
                    copyBounded(input, out, candidate.size) { buffer, count ->
                        cancellation.ensureActive()
                        hash.update(buffer, 0, count)
                    }
                }
            }
            file.setReadOnly()
            if (total != candidate.size || hash.digest().hex() != candidate.digest) throw BadUpdate()
            val apk = pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
                ?: throw BadUpdate()
            if (apk.packageName != FORK_PACKAGE || context.packageName != FORK_PACKAGE ||
                signer(apk) != FORK_SIGNER || signer(apk) != signer(installed) ||
                PackageInfoCompat.getLongVersionCode(apk) != candidate.code ||
                PackageInfoCompat.getLongVersionCode(installed) >= candidate.code ||
                apk.versionName != candidate.name ||
                (apk.applicationInfo?.minSdkVersion ?: Int.MAX_VALUE) > Build.VERSION.SDK_INT) throw BadUpdate()
            cancellation.ensureActive()
            keep = true
            file
        } finally {
            if (!keep) file.delete()
        }
    }

    private fun signer(info: PackageInfo): String? = info.signingInfo?.apkContentsSigners?.singleOrNull()
        ?.toByteArray()?.let { MessageDigest.getInstance("SHA-256").digest(it).hex() }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
}

private fun text(input: InputStream, max: Long): String = java.io.ByteArrayOutputStream().use { out ->
    copyBounded(input, out, max)
    out.toString(Charsets.UTF_8.name())
}

private fun copyBounded(input: InputStream, out: OutputStream, max: Long, onBytes: (ByteArray, Int) -> Unit = { _, _ -> }): Long {
    val buffer = ByteArray(8192)
    var total = 0L
    while (true) {
        val count = input.read(buffer)
        if (count == -1) return total
        total += count
        if (total > max) throw BadUpdate()
        onBytes(buffer, count)
        out.write(buffer, 0, count)
    }
}

private fun <T> request(start: String, asset: Boolean, body: (InputStream, String) -> T): T {
    var uri = URI(start)
    repeat(4) { hop ->
        val allowed = if (!asset) uri.host == "api.github.com" && uri.path == "/repos/$FORK_REPO/releases"
            else if (hop == 0) uri.host == "github.com" && uri.path.startsWith("/$FORK_REPO/releases/download/")
            else uri.host == "release-assets.githubusercontent.com" || uri.host == "objects.githubusercontent.com"
        if (!allowed || uri.scheme != "https" || uri.userInfo != null || uri.port !in listOf(-1, 443) || uri.fragment != null) throw BadUpdate()
        val conn = uri.toURL().openConnection() as HttpsURLConnection
        try {
            conn.requestMethod = "GET"
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.setRequestProperty("User-Agent", "CallRecorderForkUpdater")
            if (!asset) conn.setRequestProperty("Accept", "application/vnd.github+json")
            when (conn.responseCode) {
                200 -> return conn.inputStream.use { body(it, conn.getHeaderField("Link").orEmpty()) }
                301, 302, 303, 307, 308 -> {
                    if (!asset) throw BadUpdate()
                    uri = uri.resolve(conn.getHeaderField("Location") ?: throw BadUpdate())
                }
                else -> throw CheckUnavailable()
            }
        } finally {
            conn.disconnect()
        }
    }
    throw BadUpdate()
}
