package fr.filebrother.transfer

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import fr.filebrother.data.net.Api
import fr.filebrother.data.net.Entry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Downloads files into the app cache for previews, "Open with" and sharing.
 * A file is reused as long as its server path, size and mtime are unchanged.
 */
object CacheFiles {
    private fun dir(context: Context) = File(context.cacheDir, "shared").apply { mkdirs() }

    private fun keyFor(path: String, e: Entry): String {
        val d = MessageDigest.getInstance("SHA-1").digest("$path|${e.size}|${e.mtime}".toByteArray())
        return d.take(8).joinToString("") { "%02x".format(it) }
    }

    suspend fun fetch(
        context: Context,
        api: Api,
        path: String,
        entry: Entry,
        onProgress: (Float) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        val folder = File(dir(context), keyFor(path, entry)).apply { mkdirs() }
        val target = File(folder, entry.name)
        if (target.exists() && target.length() == entry.size) return@withContext target
        trim(context)
        val tmp = File(folder, ".part")
        api.openDownload(path).use { resp ->
            val body = resp.body!!
            val total = body.contentLength().takeIf { it > 0 } ?: entry.size
            tmp.outputStream().use { out ->
                body.byteStream().use { input ->
                    copyWithProgress(input, out, total) { onProgress(it / 100f) }
                }
            }
        }
        if (!tmp.renameTo(target)) throw java.io.IOException("Cannot write cache file")
        target
    }

    fun uriFor(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    fun shareIntent(context: Context, files: List<Pair<File, String>>): Intent {
        val uris = ArrayList(files.map { uriFor(context, it.first) })
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = files[0].second
                putExtra(Intent.EXTRA_STREAM, uris[0])
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = commonMime(files.map { it.second })
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
        }
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, null)
    }

    fun openWithIntent(context: Context, file: File, mime: String): Intent =
        Intent.createChooser(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uriFor(context, file), mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            null,
        )

    private fun commonMime(mimes: List<String>): String {
        val distinct = mimes.distinct()
        if (distinct.size == 1) return distinct[0]
        val tops = distinct.map { it.substringBefore('/') }.distinct()
        return if (tops.size == 1) "${tops[0]}/*" else "*/*"
    }

    /** Keeps the cache under ~500 MB by deleting the oldest entries. */
    private fun trim(context: Context) {
        val entries = dir(context).listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = entries.sumOf { d -> d.walkBottomUp().filter { it.isFile }.sumOf { it.length() } }
        for (d in entries) {
            if (total < 500L * 1024 * 1024) break
            val size = d.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
            d.deleteRecursively()
            total -= size
        }
    }
}
