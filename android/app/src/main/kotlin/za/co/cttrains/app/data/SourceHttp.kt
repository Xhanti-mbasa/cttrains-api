package za.co.cttrains.app.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*

class HttpStatusException(val status: Int): IOException(if(status==429) "The service asked us to slow down. Try again later." else "Service returned HTTP $status.")

class SourceHttp(cookies: Boolean = false, redirects: Boolean = true) {
    private class HostPolicy(val allowed: Set<String>?) {
        fun permits(url: HttpUrl): Boolean = url.isHttps && url.username.isEmpty() &&
            url.password.isEmpty() && (allowed == null || url.host in allowed)
    }

    private val jar=object: CookieJar {
        private val values=mutableListOf<Cookie>()
        @Synchronized override fun saveFromResponse(url: HttpUrl,cookies: List<Cookie>) { cookies.forEach { next -> values.removeAll { it.name==next.name && it.domain==next.domain }; values+=next } }
        @Synchronized override fun loadForRequest(url: HttpUrl)=values.filter { it.matches(url) && it.expiresAt>System.currentTimeMillis() }
    }
    private val client=OkHttpClient.Builder().connectTimeout(15,TimeUnit.SECONDS).readTimeout(30,TimeUnit.SECONDS).callTimeout(45,TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false)
        .cookieJar(if(cookies) jar else CookieJar.NO_COOKIES)
        .addInterceptor { chain ->
            var request = chain.request()
            val policy = checkNotNull(request.tag(HostPolicy::class.java))
            if (!policy.permits(request.url)) throw IOException("The source URL is outside the allowed service.")
            var response = chain.proceed(request)
            var hops = 0
            while (redirects && response.code in setOf(300, 301, 302, 303, 307, 308)) {
                val location = response.header("Location") ?: break
                response.close()
                val target = request.url.resolve(location)
                if (target == null || !policy.permits(target)) throw IOException("The source redirected outside the allowed service.")
                if (++hops > 5) throw IOException("The source redirected too many times.")
                val changesOrigin = request.url.host != target.host || request.url.port != target.port
                val builder = request.newBuilder().url(target)
                val useGet = response.code in setOf(300, 301, 302, 303) && request.method !in setOf("GET", "HEAD")
                if (useGet) {
                    builder.get().removeHeader("Content-Length").removeHeader("Content-Type").removeHeader("Transfer-Encoding")
                }
                if (changesOrigin) {
                    if (!useGet && request.body != null) throw IOException("The source redirected a request body to another origin.")
                    builder.removeHeader("Authorization").removeHeader("Cookie").removeHeader("Proxy-Authorization").removeHeader("Host")
                }
                request = builder.build()
                response = chain.proceed(request)
            }
            response
        }.build()
    suspend fun bytes(request: Request,limit: Int=8*1024*1024,allowedHosts: Set<String>?=null): ByteArray = suspendCancellableCoroutine { continuation ->
        val call=client.newCall(request.newBuilder()
            .tag(HostPolicy::class.java, HostPolicy(allowedHosts?.toSet()))
            .header("User-Agent","CTTrains-Android/1.6 (community app; https://github.com/Xhanti-mbasa)").build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object: Callback {
            override fun onFailure(call: Call,e: IOException) { if(continuation.isActive) continuation.resumeWithException(e) }
            override fun onResponse(call: Call,response: Response) {
                try { response.use {
                    if (!it.isSuccessful) throw HttpStatusException(it.code)
                    val body=it.body ?: throw IOException("Empty response.")
                    require(body.contentLength()<=limit)
                    val output=java.io.ByteArrayOutputStream();body.byteStream().use { input -> val buffer=ByteArray(16384); var read=input.read(buffer)
                        while(read>=0) { if(output.size()+read>limit) throw IOException("The response is too large.");output.write(buffer,0,read);read=input.read(buffer) } }
                    if(continuation.isActive) continuation.resume(output.toByteArray())
                } } catch(e: Exception) { if(continuation.isActive) continuation.resumeWithException(e) }
            }
        })
    }
    suspend fun get(url: String,limit: Int=8*1024*1024,hosts: Set<String>?=null)=bytes(Request.Builder().url(url).build(),limit,hosts).toString(Charsets.UTF_8)
}
