package io.github.zyrouge.symphony.services.spotizer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.URLEncoder
import kotlin.coroutines.resumeWithException
import java.util.concurrent.TimeUnit

class SpotizerApiException(val statusCode: Int, message: String) : Exception(message)

class SpotizerClient(private val settings: SpotizerSettings) {
    val http: OkHttpClient = OkHttpClient.Builder().addInterceptor(io.github.zyrouge.symphony.services.diagnostics.DiagnosticInterceptor("spotizer"))
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun baseUrl(server: String = settings.serverBaseUrl.value) = server.trimEnd('/').removeSuffix("/v1")

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    fun buildRequest(url: String, server: String = settings.serverBaseUrl.value): Request.Builder {
        val builder = Request.Builder().url(url)
        val clientKey = settings.clientKeyForServer(server)
        if (clientKey.isNotBlank()) {
            builder.header("X-Client-Key", clientKey)
        }
        return builder
    }

    private fun getBody(url: String, server: String = settings.serverBaseUrl.value): String =
        http.newCall(buildRequest(url, server).get().build()).execute().use(::readBody)

    private fun readBody(response: Response): String {
        if (!response.isSuccessful) {
            throw SpotizerApiException(response.code, "Spotizer API returned HTTP ${response.code}")
        }
        return response.body?.string().orEmpty()
    }

    suspend fun searchTracks(
        query: String,
        limit: Int = 25,
        offset: Int = 0,
        server: String = settings.serverBaseUrl.value,
    ): SpotizerTrackSearchResponse = suspendCancellableCoroutine { continuation ->
        val url = baseUrl(server) + "/v1/search?q=" + encode(query) +
            "&type=track&limit=" + limit + "&offset=" + offset
        val call = http.newCall(buildRequest(url, server).get().build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    json.decodeFromString<SpotizerTrackSearchResponse>(response.use(::readBody))
                }
                if (continuation.isActive) continuation.resumeWith(result)
            }
        })
    }

    suspend fun searchAlbums(
        query: String,
        limit: Int = 25,
        offset: Int = 0,
    ): SpotizerAlbumSearchResponse = withContext(Dispatchers.IO) {
        json.decodeFromString<SpotizerAlbumSearchResponse>(
            getBody(
                baseUrl() + "/v1/search?q=" + encode(query) +
                        "&type=album&limit=" + limit + "&offset=" + offset
            )
        )
    }

    suspend fun searchArtists(
        query: String,
        limit: Int = 25,
        offset: Int = 0,
    ): SpotizerArtistSearchResponse = withContext(Dispatchers.IO) {
        json.decodeFromString<SpotizerArtistSearchResponse>(
            getBody(
                baseUrl() + "/v1/search?q=" + encode(query) +
                        "&type=artist&limit=" + limit + "&offset=" + offset
            )
        )
    }

    suspend fun getAlbum(id: Long): SpotizerAlbum = withContext(Dispatchers.IO) {
        json.decodeFromString<SpotizerAlbum>(getBody(baseUrl() + "/v1/albums/" + id))
    }

    suspend fun getArtist(id: Long): SpotizerArtist = withContext(Dispatchers.IO) {
        json.decodeFromString<SpotizerArtist>(getBody(baseUrl() + "/v1/artists/" + id))
    }

    suspend fun getTrackStatus(id: Long, quality: String, server: String = settings.serverBaseUrl.value): SpotizerTrackStatus =
        withContext(Dispatchers.IO) {
            json.decodeFromString<SpotizerTrackStatus>(
                getBody(baseUrl(server) + "/v1/tracks/" + id + "/status?quality=" + encode(quality), server)
            )
        }

    suspend fun resolveUser(platformUserId: String, displayName: String): SpotizerUser =
        withContext(Dispatchers.IO) {
            val payload = "{\"platform_user_id\":" + json.encodeToString(
                kotlinx.serialization.serializer<String>(), platformUserId
            ) + ",\"display_name\":" + json.encodeToString(
                kotlinx.serialization.serializer<String>(), displayName
            ) + "}"
            val request = buildRequest(baseUrl() + "/v1/users/resolve")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            http.newCall(request).execute().use { response ->
                val body = response.body?.string() ?: ""
                if (!response.isSuccessful) {
                    throw SpotizerApiException(response.code, "Could not resolve Spotizer user")
                }
                json.decodeFromString<SpotizerUser>(body)
            }
        }

    suspend fun updateUserSettings(userId: String, quality: String) =
        withContext(Dispatchers.IO) {
            val payload = "{\"quality\":" + json.encodeToString(
                kotlinx.serialization.serializer<String>(), quality
            ) + "}"
            val request = buildRequest(baseUrl() + "/v1/users/" + encode(userId) + "/settings")
                .patch(payload.toRequestBody(jsonMediaType))
                .build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw SpotizerApiException(response.code, "Could not update Spotizer settings")
                }
            }
        }

    fun streamUrl(id: Long, quality: String): String =
        baseUrl() + "/v1/tracks/" + id + "/stream?quality=" + encode(quality)

    fun downloadUrl(id: Long, quality: String, userId: String? = null, server: String = settings.serverBaseUrl.value): String {
        var url = baseUrl(server) + "/v1/tracks/" + id + "/download?quality=" + encode(quality)
        if (!userId.isNullOrBlank()) {
            url += "&user_id=" + encode(userId)
        }
        return url
    }
}
