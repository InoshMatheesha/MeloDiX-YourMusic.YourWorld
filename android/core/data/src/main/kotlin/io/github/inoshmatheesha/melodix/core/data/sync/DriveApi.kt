package io.github.inoshmatheesha.melodix.core.data.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** What can stop a sync, in the words the account page explains. */
enum class SyncProblem { Offline, SignInAgain, DriveFull, NewerApp, NoPlayServices, NotAllowed, Other }

class SyncException(val problem: SyncProblem, cause: Throwable? = null) : IOException(problem.name, cause)

/** A file in the app's hidden Drive folder. */
data class DriveEntry(val id: String, val name: String, val md5: String, val modifiedAt: Long)

/**
 * The hidden Melodix folder in the signed-in user's own Google Drive ("appDataFolder").
 * Melodix can see nothing else in the Drive: that is all the permission it asks for.
 */
class DriveApi(client: OkHttpClient, base: String, private val access: GoogleAccess) {

    // Nothing private goes into the shared HTTP cache.
    private val client = client.newBuilder().cache(null).build()
    private val root = base.toHttpUrl()

    /** Whose Drive this is. */
    suspend fun account(): SyncAccount {
        val user = json(get(address("drive/v3/about") { addQueryParameter("fields", "user(displayName,emailAddress,photoLink)") }))["user"] as? JsonObject
        val email = user?.string("emailAddress").orEmpty()
        return SyncAccount(user?.string("displayName")?.takeIf { it.isNotBlank() } ?: email.substringBefore('@'), email, user?.string("photoLink"))
    }

    suspend fun list(): List<DriveEntry> {
        val out = ArrayList<DriveEntry>()
        var page: String? = null
        do {
            val answer = json(
                get(
                    address("drive/v3/files") {
                        addQueryParameter("spaces", FOLDER)
                        addQueryParameter("pageSize", "100")
                        addQueryParameter("fields", "nextPageToken,files(id,name,md5Checksum,modifiedTime)")
                        page?.let { addQueryParameter("pageToken", it) }
                    },
                ),
            )
            (answer["files"] as? JsonArray).orEmpty().forEach { e ->
                val o = e as? JsonObject ?: return@forEach
                val at = o.string("modifiedTime")?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
                out += DriveEntry(o.string("id") ?: return@forEach, o.string("name").orEmpty(), o.string("md5Checksum").orEmpty(), at ?: 0)
            }
            page = answer.string("nextPageToken")
        } while (page != null)
        return out
    }

    suspend fun read(id: String): String = withContext(Dispatchers.IO) {
        val bytes = get(address("drive/v3/files/$id") { addQueryParameter("alt", "media") })
        // Some networks unpack it on the way.
        if (bytes.size < 2 || bytes[0] != 0x1f.toByte() || bytes[1] != 0x8b.toByte()) return@withContext bytes.decodeToString()
        GZIPInputStream(ByteArrayInputStream(bytes)).use { zip ->
            // A file that unpacks to something huge is not one of ours.
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = zip.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > MAX_BYTES) throw IOException("sync file too big")
            }
            out.toString("UTF-8")
        }
    }

    /** Puts [text] into file [id], or into a new file called [name]. Returns the file's id. */
    suspend fun write(id: String?, name: String, text: String): String {
        val zipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(text.toByteArray()) } }.toByteArray().toRequestBody(GZIP)
        val answer = if (id != null) {
            call { url(address("upload/drive/v3/files/$id") { addQueryParameter("uploadType", "media"); addQueryParameter("fields", "id") }).patch(zipped) }
        } else {
            val about = """{"name":"$name","parents":["$FOLDER"]}""".toRequestBody(JSON)
            val both = MultipartBody.Builder().setType(RELATED).addPart(about).addPart(zipped).build()
            call { url(address("upload/drive/v3/files") { addQueryParameter("uploadType", "multipart"); addQueryParameter("fields", "id") }).post(both) }
        }
        return json(answer).string("id") ?: throw SyncException(SyncProblem.Other)
    }

    suspend fun delete(id: String) {
        try {
            call { url(address("drive/v3/files/$id")).delete() }
        } catch (e: MissingFile) {
            // Gone already: fine.
        }
    }

    private suspend fun get(url: HttpUrl) = call { url(url) }

    /** Runs a request; a refused key is renewed once. */
    private suspend fun call(build: Request.Builder.() -> Unit): ByteArray = withContext(Dispatchers.IO) {
        var token = access.token() ?: throw SyncException(SyncProblem.SignInAgain)
        repeat(2) { round ->
            val request = Request.Builder().apply(build).header("Authorization", "Bearer $token").build()
            try {
                client.newCall(request).execute().use { answer ->
                    val body = answer.body.bytes()
                    if (answer.isSuccessful) return@withContext body
                    if (answer.code == 401 && round == 0) return@use
                    throw problem(answer.code, body.decodeToString())
                }
            } catch (e: SyncException) {
                throw e
            } catch (e: IOException) {
                throw if (e is MissingFile) e else SyncException(SyncProblem.Offline, e)
            }
            access.refused(token)
            token = access.token() ?: throw SyncException(SyncProblem.SignInAgain)
        }
        throw SyncException(SyncProblem.SignInAgain)
    }

    private class MissingFile : IOException("no such file")

    private fun problem(code: Int, body: String): IOException = when {
        code == 401 -> SyncException(SyncProblem.SignInAgain)
        code == 404 -> MissingFile()
        code == 403 && "storageQuotaExceeded" in body -> SyncException(SyncProblem.DriveFull)
        code == 403 && ("insufficientPermissions" in body || "insufficientScopes" in body) -> SyncException(SyncProblem.NotAllowed)
        // Busy or down: the next sync tries again.
        else -> SyncException(SyncProblem.Other, IOException("Drive answered $code: ${body.take(300)}"))
    }

    private fun address(path: String, build: HttpUrl.Builder.() -> Unit = {}) = root.newBuilder().addPathSegments(path).apply(build).build()
    private fun json(bytes: ByteArray) = try {
        Json.parseToJsonElement(bytes.decodeToString()).jsonObject
    } catch (e: IllegalArgumentException) {
        // A Wi-Fi login page and the like.
        throw SyncException(SyncProblem.Offline, e)
    }

    private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    companion object {
        const val GOOGLE = "https://www.googleapis.com/"
        const val SCOPE = "https://www.googleapis.com/auth/drive.appdata"
        private const val FOLDER = "appDataFolder"
        private const val MAX_BYTES = 64 * 1024 * 1024
        private val GZIP = "application/gzip".toMediaType()
        private val JSON = "application/json; charset=UTF-8".toMediaType()
        private val RELATED = "multipart/related".toMediaType()
    }
}
