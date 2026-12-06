package uz.chorva.sanash

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Server manzilini telefonda saqlash */
object Prefs {
    private const val NAME = "chorva"
    private const val KEY_URL = "server_url"
    const val DEFAULT_URL = "http://192.168.1.100:8000"

    fun serverUrl(ctx: Context): String =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString(KEY_URL, DEFAULT_URL)!!

    fun setServerUrl(ctx: Context, url: String) =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_URL, url.trim().trimEnd('/')).apply()
}

data class JobStatus(
    val status: String,          // navbatda | jarayonda | tayyor | xato
    val progress: Float,
    val error: String?,
    val counts: Map<String, Int>, // tur -> sof son
    val entered: Int,
    val exited: Int,
    val total: Int,
    val model: String?,
    val confidence: String? = null,      // yuqori | o'rta | past
    val warnings: List<String> = emptyList(),
)

class Api(private val baseUrl: String) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.MINUTES)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /** Videoni serverga yuklaydi, job_id qaytaradi */
    suspend fun upload(
        cr: ContentResolver,
        uri: Uri,
        orientation: String,
        linePos: Float,
        onProgress: (Float) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val length = try {
            cr.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        } catch (e: Exception) { -1L }

        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("line_orientation", orientation)
            .addFormDataPart("line_pos", "%.3f".format(java.util.Locale.US, linePos))
            .addFormDataPart("file", "video.mp4", UriRequestBody(cr, uri, length, onProgress))
            .build()

        val req = Request.Builder().url("$baseUrl/videos").post(body).build()
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw Exception("Server xatosi ${resp.code}: $text")
            JSONObject(text).getString("job_id")
        }
    }

    suspend fun status(jobId: String): JobStatus = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("$baseUrl/jobs/$jobId").get().build()
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw Exception("Server xatosi ${resp.code}")
            val j = JSONObject(text)
            val counts = linkedMapOf<String, Int>()
            var entered = 0; var exited = 0; var total = 0
            var model: String? = null
            var confidence: String? = null
            val warnings = mutableListOf<String>()
            val res = j.optJSONObject("result")
            if (res != null) {
                val turlar = res.getJSONObject("turlar")
                turlar.keys().forEach { k -> counts[k] = turlar.getJSONObject(k).getInt("sof") }
                val jami = res.getJSONObject("jami")
                entered = jami.getInt("kirdi"); exited = jami.getInt("chiqdi"); total = jami.getInt("sof")
                model = res.optString("model")
                confidence = res.optString("ishonch").ifEmpty { null }
                res.optJSONArray("ogohlantirishlar")?.let { arr ->
                    for (i in 0 until arr.length()) warnings.add(arr.getString(i))
                }
            }
            JobStatus(
                status = j.getString("status"),
                progress = j.optDouble("progress", 0.0).toFloat(),
                error = if (j.isNull("error")) null else j.optString("error"),
                counts = counts, entered = entered, exited = exited, total = total, model = model,
                confidence = confidence, warnings = warnings,
            )
        }
    }

    fun resultVideoUrl(jobId: String) = "$baseUrl/jobs/$jobId/video"
}

/** Faylni bo'laklab o'qib yuboradi va foizni ko'rsatadi */
private class UriRequestBody(
    private val cr: ContentResolver,
    private val uri: Uri,
    private val length: Long,
    private val onProgress: (Float) -> Unit,
) : RequestBody() {
    override fun contentType() = "video/mp4".toMediaType()
    override fun contentLength() = length
    override fun writeTo(sink: BufferedSink) {
        val input = cr.openInputStream(uri) ?: throw Exception("Videoni o'qib bo'lmadi")
        input.use {
            val buf = ByteArray(64 * 1024)
            var sent = 0L
            while (true) {
                val n = it.read(buf)
                if (n < 0) break
                sink.write(buf, 0, n)
                sent += n
                if (length > 0) onProgress(sent.toFloat() / length)
            }
        }
    }
}
