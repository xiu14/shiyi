package party.biatch.shiyi.net

import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.TimeUnit

data class Endpoint(val baseUrl: String, val apiKey: String?)
typealias EndpointSource = suspend () -> Endpoint

object HttpClients {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    val streamingClient: OkHttpClient = streaming(client)

    internal fun streaming(client: OkHttpClient): OkHttpClient =
        client.newBuilder().readTimeout(120, TimeUnit.SECONDS).build()
}

fun normalizeBaseUrl(raw: String): String {
    val base = raw.trim().trimEnd('/')
    if (base.isEmpty()) return base
    val url = base.toHttpUrlOrNull()
        ?: return if (base.endsWith("/v1")) base else "$base/v1"
    val path = url.encodedPath.trimEnd('/')
    return url.newBuilder()
        .encodedPath(if (path.endsWith("/v1")) path else "$path/v1")
        .build().toString().trimEnd('/')
}
