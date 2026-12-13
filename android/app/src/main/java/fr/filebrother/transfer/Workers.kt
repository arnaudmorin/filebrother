package fr.filebrother.transfer

import android.app.Notification
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import fr.filebrother.FileBrotherApp
import fr.filebrother.MainActivity
import fr.filebrother.data.net.ApiException
import fr.filebrother.data.net.baseName
import fr.filebrother.data.net.childPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

enum class ConflictPolicy { Replace, KeepBoth }

object Transfers {
    const val TAG = "transfer"
    const val TAG_UPLOAD = "upload"
    const val TAG_DOWNLOAD = "download"
    const val KEY_NAME = "name"
    const val KEY_PROGRESS = "progress"
    const val KEY_KIND = "kind"
    const val KEY_DIR = "dir"
    const val KEY_ERROR = "error"
    private val ids = AtomicInteger(1000)

    private val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun download(context: Context, path: String, size: Long) {
        val req = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf("path" to path, "size" to size, KEY_NAME to baseName(path), KEY_KIND to "download"))
            .setConstraints(constraints)
            .addTag(TAG)
            .addTag(TAG_DOWNLOAD)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("dl:$path", ExistingWorkPolicy.KEEP, req)
    }

    /**
     * Copies a document into the app cache. Used for files shared from other apps,
     * whose temporary read grant may be gone by the time the upload worker runs.
     */
    fun stage(context: Context, uri: Uri): java.io.File {
        val name = displayName(context, uri)
        val dir = java.io.File(context.cacheDir, "outgoing/${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val f = java.io.File(dir, name)
        context.contentResolver.openInputStream(uri)?.use { input ->
            f.outputStream().use { input.copyTo(it, 64 * 1024) }
        } ?: throw IOException("Can't read $name")
        return f
    }

    fun upload(context: Context, staged: java.io.File, dir: String, policy: ConflictPolicy) =
        upload(context, CacheFiles.uriFor(context, staged), dir, policy, staged.parentFile?.absolutePath)

    fun upload(context: Context, uri: Uri, dir: String, policy: ConflictPolicy, stagedDir: String? = null) {
        // Keep read access to documents picked through the system picker.
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val name = displayName(context, uri)
        val req = OneTimeWorkRequestBuilder<UploadWorker>()
            .setInputData(
                workDataOf(
                    "uri" to uri.toString(), KEY_DIR to dir, KEY_NAME to name,
                    "policy" to policy.name, KEY_KIND to "upload", "staged" to stagedDir,
                )
            )
            .setConstraints(constraints)
            .addTag(TAG)
            .addTag(TAG_UPLOAD)
            .build()
        WorkManager.getInstance(context).enqueue(req)
    }

    fun displayName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { if (it.isNotBlank()) return sanitize(it) }
        }
        return sanitize(uri.lastPathSegment?.substringAfterLast('/') ?: "file")
    }

    fun sizeOf(context: Context, uri: Uri): Long {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0)
        }
        return -1
    }

    private fun sanitize(n: String) = n.replace('/', '_').replace('\\', '_').trim().ifEmpty { "file" }

    fun nextNotificationId() = ids.incrementAndGet()
}

private fun Context.progressNotification(title: String, text: String, progress: Int, indeterminate: Boolean): Notification =
    NotificationCompat.Builder(this, FileBrotherApp.CHANNEL_TRANSFERS)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle(title)
        .setContentText(text)
        .setOnlyAlertOnce(true)
        .setOngoing(true)
        .setProgress(100, progress, indeterminate)
        .build()

private fun Context.doneNotification(id: Int, title: String, text: String, intent: PendingIntent?) {
    val n = NotificationCompat.Builder(this, FileBrotherApp.CHANNEL_DONE)
        .setSmallIcon(android.R.drawable.stat_sys_download_done)
        .setContentTitle(title)
        .setContentText(text)
        .setAutoCancel(true)
        .apply { intent?.let { setContentIntent(it) } }
        .build()
    val allowed = Build.VERSION.SDK_INT < 33 ||
        checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    if (allowed) NotificationManagerCompat.from(this).notify(id, n)
}

private fun Context.openAppIntent(): PendingIntent = PendingIntent.getActivity(
    this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
)

private fun foregroundInfo(id: Int, n: Notification) =
    if (Build.VERSION.SDK_INT >= 34) ForegroundInfo(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    else ForegroundInfo(id, n)

private fun friendly(e: Throwable): String = when (e) {
    is ApiException -> e.message ?: "Server error"
    is IOException -> "Network error: ${e.message ?: "connection lost"}"
    else -> e.message ?: e.javaClass.simpleName
}

/** Downloads a server file into the public Downloads/FileBrother folder. */
class DownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    private val notifId = Transfers.nextNotificationId()

    override suspend fun getForegroundInfo() =
        foregroundInfo(notifId, applicationContext.progressNotification("Downloading", inputData.getString(Transfers.KEY_NAME) ?: "", 0, true))

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val path = inputData.getString("path") ?: return@withContext Result.failure()
        val name = baseName(path)
        val api = FileBrotherApp.instance.session.api()
            ?: return@withContext Result.failure(workDataOf(Transfers.KEY_ERROR to "Not connected"))
        runCatching { setForeground(getForegroundInfo()) }

        val resolver = applicationContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FileBrother")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        var target: Uri? = null
        try {
            api.openDownload(path).use { resp ->
                val body = resp.body ?: throw IOException("Empty response")
                body.contentType()?.let { values.put(MediaStore.Downloads.MIME_TYPE, "${it.type}/${it.subtype}") }
                target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IOException("Cannot create file in Downloads")
                val total = body.contentLength()
                resolver.openOutputStream(target!!)!!.use { out ->
                    body.byteStream().use { input ->
                        copyWithProgress(input, out, total) { pct ->
                            setProgressAsync(workDataOf(Transfers.KEY_PROGRESS to pct, Transfers.KEY_NAME to name, Transfers.KEY_KIND to "download"))
                            runCatching {
                                setForegroundAsync(foregroundInfo(notifId, applicationContext.progressNotification("Downloading", name, pct, total <= 0)))
                            }
                        }
                    }
                }
            }
            resolver.update(target!!, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            val open = PendingIntent.getActivity(
                applicationContext, notifId,
                Intent(Intent.ACTION_VIEW).setDataAndType(target, resolver.getType(target!!))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE,
            )
            applicationContext.doneNotification(notifId, "Downloaded", "$name · Downloads/FileBrother", open)
            Result.success(workDataOf(Transfers.KEY_NAME to name, Transfers.KEY_KIND to "download"))
        } catch (e: Exception) {
            target?.let { runCatching { resolver.delete(it, null, null) } }
            applicationContext.doneNotification(notifId, "Download failed", "$name: ${friendly(e)}", applicationContext.openAppIntent())
            Result.failure(workDataOf(Transfers.KEY_ERROR to friendly(e), Transfers.KEY_NAME to name, Transfers.KEY_KIND to "download"))
        }
    }
}

/** Streams a content:// document to the server. */
class UploadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    private val notifId = Transfers.nextNotificationId()

    override suspend fun getForegroundInfo() =
        foregroundInfo(notifId, applicationContext.progressNotification("Uploading", inputData.getString(Transfers.KEY_NAME) ?: "", 0, true))

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val uri = Uri.parse(inputData.getString("uri") ?: return@withContext Result.failure())
        val dir = inputData.getString(Transfers.KEY_DIR) ?: "/"
        val name = inputData.getString(Transfers.KEY_NAME) ?: "file"
        val policy = ConflictPolicy.valueOf(inputData.getString("policy") ?: ConflictPolicy.KeepBoth.name)
        val api = FileBrotherApp.instance.session.api()
            ?: return@withContext Result.failure(workDataOf(Transfers.KEY_ERROR to "Not connected"))
        runCatching { setForeground(getForegroundInfo()) }
        val ctx = applicationContext
        val size = Transfers.sizeOf(ctx, uri)
        val type = ctx.contentResolver.getType(uri)?.toMediaTypeOrNull()

        val body = object : RequestBody() {
            override fun contentType(): MediaType? = type
            override fun contentLength() = size
            override fun writeTo(sink: BufferedSink) {
                val input = ctx.contentResolver.openInputStream(uri) ?: throw IOException("Cannot read file")
                input.use {
                    copyWithProgress(it, sink.outputStream(), size) { pct ->
                        setProgressAsync(workDataOf(Transfers.KEY_PROGRESS to pct, Transfers.KEY_NAME to name, Transfers.KEY_KIND to "upload"))
                        runCatching {
                            setForegroundAsync(foregroundInfo(notifId, ctx.progressNotification("Uploading", name, pct, size <= 0)))
                        }
                    }
                }
            }
        }

        try {
            var finalName = name
            var attempt = 0
            while (true) {
                val code = api.upload(childPath(dir, finalName), body, overwrite = policy == ConflictPolicy.Replace)
                if (code != 409) break
                attempt++
                if (attempt > 50) throw IOException("Too many files named $name")
                finalName = numbered(name, attempt)
            }
            ctx.doneNotification(notifId, "Uploaded", "$finalName → $dir", ctx.openAppIntent())
            Result.success(workDataOf(Transfers.KEY_NAME to finalName, Transfers.KEY_DIR to dir, Transfers.KEY_KIND to "upload"))
        } catch (e: Exception) {
            ctx.doneNotification(notifId, "Upload failed", "$name: ${friendly(e)}", ctx.openAppIntent())
            Result.failure(workDataOf(Transfers.KEY_ERROR to friendly(e), Transfers.KEY_NAME to name, Transfers.KEY_KIND to "upload"))
        } finally {
            inputData.getString("staged")?.let { java.io.File(it).deleteRecursively() }
        }
    }
}

/** "photo.jpg", 2 -> "photo (2).jpg" */
fun numbered(name: String, n: Int): String {
    val dot = name.lastIndexOf('.')
    return if (dot > 0) "${name.substring(0, dot)} ($n)${name.substring(dot)}" else "$name ($n)"
}

inline fun copyWithProgress(
    input: java.io.InputStream,
    out: java.io.OutputStream,
    total: Long,
    onProgress: (Int) -> Unit,
) {
    val buf = ByteArray(64 * 1024)
    var done = 0L
    var lastPct = -1
    var lastTime = 0L
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
        done += n
        val pct = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 100) else 0
        val now = System.currentTimeMillis()
        if (pct != lastPct && now - lastTime > 300) {
            lastPct = pct; lastTime = now
            onProgress(pct)
        }
    }
    out.flush()
}

/** Re-exported for the UI layer. */
fun Data.kind() = getString(Transfers.KEY_KIND)
