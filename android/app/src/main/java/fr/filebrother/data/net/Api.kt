package fr.filebrother.data.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException

class ApiException(val code: Int, message: String) : IOException(message)

@Serializable
data class Entry(
    val name: String,
    val isDir: Boolean,
    val size: Long = 0,
    val mtime: Long = 0,
    val mime: String = "application/octet-stream",
)

@Serializable
data class Listing(val path: String, val entries: List<Entry>)

@Serializable
data class SearchHit(
    val name: String,
    val isDir: Boolean,
    val size: Long = 0,
    val mtime: Long = 0,
    val mime: String = "application/octet-stream",
    val path: String,
    val score: Int = 0,
    val positions: List<Int> = emptyList(),
) {
    fun toEntry() = Entry(name, isDir, size, mtime, mime)
}

@Serializable
data class SearchResult(val results: List<SearchHit>, val truncated: Boolean = false)

@Serializable
private data class LoginRequest(val password: String, val device: String)

@Serializable
private data class LoginResponse(val token: String)

@Serializable
private data class ErrorResponse(val error: String = "")

@Serializable
private data class PathRequest(val path: String)

@Serializable
private data class MoveRequest(val from: String, val to: String)

val json = Json { ignoreUnknownKeys = true }
private val JSON_TYPE = "application/json".toMediaType()

/** Joins a directory path and a name into a server path ("/a" + "b" -> "/a/b"). */
fun childPath(dir: String, name: String) = if (dir == "/" || dir.isEmpty()) "/$name" else "$dir/$name"
fun parentPath(path: String): String = path.substringBeforeLast('/', "").ifEmpty { "/" }
fun baseName(path: String): String = path.substringAfterLast('/')

/**
 * Thin client for the FileBrother server API. [client] must already pin the
 * server certificate and add the bearer token (see Session).
 */
class Api(val baseUrl: String, val client: OkHttpClient) {
    private val base: HttpUrl = baseUrl.toHttpUrl()

    fun url(endpoint: String, vararg query: Pair<String, String>): HttpUrl =
        base.newBuilder().addPathSegments(endpoint.trimStart('/')).apply {
            query.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()

    fun fileUrl(path: String) = url("api/file", "path" to path)
    fun thumbUrl(path: String, size: Int, mtime: Long) =
        url("api/thumb", "path" to path, "size" to size.toString(), "v" to mtime.toString())

    private suspend fun call(req: Request): String = withContext(Dispatchers.IO) {
        client.newCall(req).execute().use { resp -> resp.bodyOrThrow() }
    }

    suspend fun login(password: String, device: String): String {
        val body = json.encodeToString(LoginRequest(password, device)).toRequestBody(JSON_TYPE)
        val text = call(Request.Builder().url(url("api/login")).post(body).build())
        return json.decodeFromString<LoginResponse>(text).token
    }

    suspend fun logout() {
        runCatching { call(Request.Builder().url(url("api/logout")).post(ByteArray(0).toRequestBody()).build()) }
    }

    suspend fun list(path: String): Listing =
        json.decodeFromString(call(Request.Builder().url(url("api/list", "path" to path)).build()))

    suspend fun search(path: String, query: String): SearchResult =
        json.decodeFromString(call(Request.Builder().url(url("api/search", "path" to path, "q" to query)).build()))

    suspend fun mkdir(path: String) {
        call(Request.Builder().url(url("api/mkdir")).post(json.encodeToString(PathRequest(path)).toRequestBody(JSON_TYPE)).build())
    }

    suspend fun move(from: String, to: String) {
        call(Request.Builder().url(url("api/move")).post(json.encodeToString(MoveRequest(from, to)).toRequestBody(JSON_TYPE)).build())
    }

    suspend fun delete(path: String) {
        call(Request.Builder().url(url("api/file", "path" to path)).delete().build())
    }

    /** Reads at most [maxBytes] from the start of a file. Returns bytes and whether it was cut. */
    suspend fun head(path: String, maxBytes: Int): Pair<ByteArray, Boolean> = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(fileUrl(path)).header("Range", "bytes=0-${maxBytes - 1}").build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) resp.bodyOrThrow()
            val total = resp.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
            val bytes = resp.body!!.byteStream().use { it.readNBytesCompat(maxBytes) }
            bytes to ((total ?: bytes.size.toLong()) > bytes.size)
        }
    }

    /** Opens a streaming download; caller must close the response. */
    fun openDownload(path: String): Response {
        val resp = client.newCall(Request.Builder().url(fileUrl(path)).build()).execute()
        if (!resp.isSuccessful) resp.use { it.bodyOrThrow() }
        return resp
    }

    /** Blocking upload; returns the HTTP status (201 ok, 409 conflict) or throws. */
    fun upload(path: String, body: RequestBody, overwrite: Boolean): Int {
        val req = Request.Builder()
            .url(url("api/file", "path" to path, "overwrite" to if (overwrite) "1" else "0"))
            // The server answers 409 before reading the body, so with 100-continue
            // a name conflict doesn't cost a full upload.
            .header("Expect", "100-continue")
            .put(body)
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 409) return 409
            resp.bodyOrThrow()
            return resp.code
        }
    }
}

private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var remaining = n
    while (remaining > 0) {
        val r = read(buf, 0, minOf(buf.size, remaining))
        if (r < 0) break
        out.write(buf, 0, r)
        remaining -= r
    }
    return out.toByteArray()
}

fun Response.bodyOrThrow(): String {
    val text = body?.string().orEmpty()
    if (isSuccessful) return text
    val msg = runCatching { json.decodeFromString<ErrorResponse>(text).error }.getOrNull()
        ?.takeIf { it.isNotBlank() } ?: "Server error ($code)"
    throw ApiException(code, msg.replaceFirstChar { it.uppercase() })
}
