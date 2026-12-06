package app.tubereway.net

import okhttp3.Call
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.InetAddress
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLSession

/**
 * Reaching YouTube from a network that filters it by NAME, with no server of ours in between.
 *
 * Measured from Iran (2026-11-30):
 * - DNS for youtube.com / googlevideo.com answers 10.10.34.36 (hijacked; 8.8.8.8 is intercepted too).
 * - A TLS hello naming youtube.com or googlevideo.com is dropped.
 * - www.google.com is open, and Google's front ends serve YouTube to a request whose TLS name is
 *   www.google.com and whose HTTP `Host` is www.youtube.com / i.ytimg.com / rrN---sn-….googlevideo.com.
 * - Cloudflare's DNS-over-HTTPS at 1.1.1.1 answers the real address of a googlevideo node.
 *
 * So every request here is sent to `https://www.google.com/<path>` with the real `Host` header, over
 * a connection to the real server's address. Nothing passes through anyone but Google.
 *
 * ⛔ PRIVACY: the certificate is still checked. The chain must be trusted by the system (OkHttp does
 * that first), and [GoogleOnlyVerifier] then accepts it only if it names a Google domain — the
 * video nodes present `*.c.docs.google.com` to a www.google.com hello, which the default verifier
 * would refuse. A connection that is not to Google fails.
 */
object Front {

    val FRONT_HOST: String get() = H.FRONT

    private val base: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .hostnameVerifier(GoogleOnlyVerifier)
        // ⚠ A video node may redirect to another node. Followed by OkHttp, the next hop would go out
        // with the new host's name on the old node's address; followed here, it is fronted again.
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor { chain ->
            val req = chain.request()
            val resp = chain.proceed(req)
            if (app.tubereway.BuildConfig.DEBUG) android.util.Log.d("TubeReway", "${resp.code} ${req.header("Host")} range=${req.header("Range")} c=${req.url.queryParameter("c")} itag=${req.url.queryParameter("itag")}")
            val loc = resp.header("Location")
            if (!resp.isRedirect || loc == null) return@addInterceptor resp
            val realHost = req.header("Host") ?: req.url.host
            val realUrl = req.url.newBuilder().host(realHost).build()
            val next = realUrl.resolve(loc) ?: return@addInterceptor resp
            resp.close()
            // A 302/303 after a POST is followed as a GET without a body (the browser rule; the Apps Script
            // relay answers its POST with 302 to a GET-only result page).
            val asGet = req.method == "POST" && resp.code in setOf(301, 302, 303)
            val nb = req.newBuilder().url(next).removeHeader("Host")
            if (asGet) nb.get()
            call(nb.build()).execute()
        }
        .build()

    /** One client per server address: OkHttp pools connections per (host, dns), so each gets its own. */
    private val byIp = ConcurrentHashMap<String, OkHttpClient>()

    private fun clientFor(ip: String): OkHttpClient = byIp.getOrPut(ip) {
        base.newBuilder().dns(FixedDns(ip)).build()
    }

    /**
     * ⛔ The front's address must NOT be the one Iran's DNS gives for www.google.com: 216.239.38.120 is
     * Google's «forcesafesearch» address, and through it YouTube runs in STRICT Restricted Mode — measured
     * 12-05 from an Iranian line: a Persian series episode answered «این ویدیو محدود شده است … سرپرست شبکه»
     * there, and «OK» with its streams through 216.239.38.119 and through ordinary front ends such as
     * 74.125.24.106 / 64.233.160.94 / 108.177.14.93 / 173.194.69.99 / 209.85.233.99 (all reachable from
     * that line, while 142.250.185.68 and others were not). So the unrestricted ones are tried at once and the
     * nearest (first to connect) is used; then the moderate address; the strict one only if nothing else answers.
     */
    private val FULL = listOf("173.194.69.99", "209.85.233.99", "108.177.14.93", "64.233.160.94", "74.125.24.106")
    private const val MODERATE = "216.239.38.119" // Google's «moderate» Restricted Mode address — far less than strict
    private const val STRICT = "216.239.38.120"

    /** The first of [ips] to accept a TCP connection within [ms], or null. Nearest wins (measured: 0.08–0.32 s). */
    private fun fastest(ips: List<String>, ms: Long): String? {
        if (ips.isEmpty()) return null
        val pool = java.util.concurrent.Executors.newFixedThreadPool(ips.size)
        val cs = java.util.concurrent.ExecutorCompletionService<String?>(pool)
        try {
            ips.forEach { ip -> cs.submit { runCatching { java.net.Socket().use { s -> s.connect(java.net.InetSocketAddress(ip, 443), ms.toInt()) }; ip }.getOrNull() } }
            val deadline = System.currentTimeMillis() + ms
            repeat(ips.size) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) return null
                val ip = runCatching { cs.poll(left, TimeUnit.MILLISECONDS)?.get() }.getOrNull()
                if (ip != null) return ip
            }
            return null
        } finally { pool.shutdownNow() }
    }

    /** Front addresses YouTube answered «restricted» through (see [distrust]); never chosen again this run. */
    private val restricted = java.util.Collections.synchronizedSet(HashSet<String>())
    @Volatile private var chosen: String? = null

    private val frontIp: String get() = chosen ?: synchronized(this) { chosen ?: pickFront().also { chosen = it } }

    private fun pickFront(): String {
        val system = runCatching { InetAddress.getAllByName(FRONT_HOST).map { it.hostAddress } }.getOrDefault(emptyList())
            .filter { it != STRICT && it != MODERATE && !it.contains(':') }
        return fastest((FULL + system).distinct().filter { it !in restricted }, 3500)
            ?: fastest(listOf(MODERATE).filter { it !in restricted }, 3000)
            ?: runCatching { InetAddress.getByName(FRONT_HOST).hostAddress }.getOrNull()
            ?: Doh.resolve(FRONT_HOST) ?: error("front unresolved")
    }

    /**
     * YouTube said «restricted by the network administrator» through the current front: that address runs
     * Restricted Mode (Google's SafeSearch addresses do, and a new one could appear on the list). Drop it and
     * pick another; true when there was one to drop.
     */
    fun distrust(): Boolean = synchronized(this) {
        val ip = chosen ?: return false
        restricted += ip; chosen = null
        byIp.remove(ip)
        true
    }

    /**
     * The request, sent through the front. [request]'s URL names the real host; the result is a call
     * to www.google.com on the address that serves that host, carrying the real `Host` header.
     */
    fun call(request: Request): Call {
        val real = request.url
        val ip = if (real.host.endsWith(H.GV)) Doh.resolve(real.host) ?: throw java.io.IOException("NODE_DNS") else frontIp
        if (proxied()) {
            // ⚠ Behind a proxy OkHttp sends the URL's host in CONNECT and never asks our Dns, so the
            // proxy would reach www.google.com instead of the video node (measured: 421). The URL
            // names the address instead, and the TLS name is set to www.google.com by [SniSocketFactory].
            val r = request.newBuilder().url(real.newBuilder().host(ip).build()).header("Host", real.host).build()
            return viaProxy.newCall(r)
        }
        val fronted = real.newBuilder().host(FRONT_HOST).build()
        val r = request.newBuilder().url(fronted).header("Host", real.host).build()
        return clientFor(ip).newCall(r)
    }

    private fun proxied(): Boolean = runCatching {
        java.net.ProxySelector.getDefault()?.select(java.net.URI("https://$FRONT_HOST/"))
            ?.any { it.type() != java.net.Proxy.Type.DIRECT } == true
    }.getOrDefault(false)

    private val viaProxy: OkHttpClient by lazy {
        val tmf = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(null as java.security.KeyStore?)
        val tm = tmf.trustManagers.first { it is javax.net.ssl.X509TrustManager } as javax.net.ssl.X509TrustManager
        val ctx = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
        base.newBuilder().sslSocketFactory(SniSocketFactory(ctx.socketFactory, FRONT_HOST), tm).build()
    }

    /** As an OkHttp [Call.Factory], for Media3's OkHttpDataSource. */
    val callFactory: Call.Factory = Call.Factory { call(it) }

    private class FixedDns(private val ip: String) : Dns {
        override fun lookup(hostname: String): List<InetAddress> = listOf(InetAddress.getByName(ip))
    }
}

/** Opens every TLS socket with [sni] as its server name, whatever address it is connected to. */
class SniSocketFactory(private val d: javax.net.ssl.SSLSocketFactory, private val sni: String) : javax.net.ssl.SSLSocketFactory() {
    override fun getDefaultCipherSuites(): Array<String> = d.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = d.supportedCipherSuites
    override fun createSocket(s: java.net.Socket, host: String, port: Int, autoClose: Boolean): java.net.Socket = d.createSocket(s, sni, port, autoClose)
    override fun createSocket(host: String, port: Int): java.net.Socket = d.createSocket(host, port)
    override fun createSocket(host: String, port: Int, local: InetAddress, lport: Int): java.net.Socket = d.createSocket(host, port, local, lport)
    override fun createSocket(host: InetAddress, port: Int): java.net.Socket = d.createSocket(host, port)
    override fun createSocket(a: InetAddress, port: Int, local: InetAddress, lport: Int): java.net.Socket = d.createSocket(a, port, local, lport)
}

/** Accepts a (system-trusted) certificate only when it was issued for a Google domain. */
object GoogleOnlyVerifier : HostnameVerifier {
    private val google get() = H.GOOGLE

    internal fun isGoogleName(name: String): Boolean {
        val n = name.lowercase().removePrefix("*.")
        return google.any { n == it || n.endsWith(".$it") }
    }

    override fun verify(hostname: String, session: SSLSession): Boolean {
        val leaf = session.peerCertificates.firstOrNull() as? X509Certificate ?: return false
        val sans = leaf.subjectAlternativeNames?.filter { it[0] == 2 }?.map { it[1] as String }.orEmpty()
        // A public CA issued this chain only to whoever controls EVERY name on it, so one Google
        // name is enough. (The video nodes' certificate also lists Google's other domains, e.g. 2mdn.net.)
        return sans.any { isGoogleName(it) }
    }
}

/** DNS over HTTPS at Cloudflare's 1.1.1.1 — reachable from Iran, and not rewritten on the way. */
object Doh {
    private val cache = ConcurrentHashMap<String, Pair<String, Long>>()
    private val client = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS).build()
    private val pool = java.util.concurrent.Executors.newCachedThreadPool()

    // Public DoH resolvers reached BY IP (their TLS certs include the IP), so there is no bootstrap DNS to
    // hijack and no server of ours. Mobile ISPs (e.g. Irancell) black-hole some of them, so ALL are asked
    // at once and the first answer wins — a blocked one costs nothing. Each was measured answering from
    // an Iranian network (12-05): Cloudflare, Google, AdGuard, DNSPod, dns.sb.
    private val servers = listOf(
        H.DOH1 to "/dns-query", H.DOH2 to "/dns-query",            // 1.1.1.1, 1.0.0.1 (Cloudflare)
        "1.1.1.2" to "/dns-query", "1.0.0.2" to "/dns-query",      // Cloudflare (alt)
        "8.8.8.8" to "/resolve", "8.8.4.4" to "/resolve",          // Google
        "94.140.14.14" to "/resolve", "94.140.15.15" to "/resolve", // AdGuard
        "1.12.12.12" to "/dns-query", "120.53.53.53" to "/dns-query", // DNSPod
        "185.222.222.222" to "/dns-query", "45.11.45.11" to "/dns-query", // dns.sb
    )

    private fun ask(server: String, path: String, host: String): String? = runCatching {
        val url = "https://$server$path".toHttpUrl().newBuilder()
            .addQueryParameter("name", host).addQueryParameter("type", "A").build()
        client.newCall(Request.Builder().url(url).header("accept", "application/dns-json").build()).execute().use { r ->
            if (!r.isSuccessful) null else parseA(r.body!!.string())
        }
    }.getOrNull()

    fun resolve(host: String): String? {
        cache[host]?.let { (ip, until) -> if (System.currentTimeMillis() < until) return ip }
        val cs = java.util.concurrent.ExecutorCompletionService<String?>(pool)
        servers.forEach { (s, p) -> cs.submit { ask(s, p, host) } }
        val deadline = System.currentTimeMillis() + 6000
        var ip: String? = null
        repeat(servers.size) {
            if (ip != null) return@repeat
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) return@repeat
            ip = runCatching { cs.poll(left, TimeUnit.MILLISECONDS)?.get() }.getOrNull()
        }
        // Last resort: the system resolver, but only a public answer (ISPs hijack blocked names to 10.x).
        if (ip == null) ip = runCatching { InetAddress.getByName(host) }.getOrNull()
            ?.takeIf { !it.isSiteLocalAddress && !it.isLoopbackAddress && !it.isLinkLocalAddress }?.hostAddress
        ip?.let { cache[host] = it to System.currentTimeMillis() + 30 * 60_000 }
        return ip
    }

    /** The first A record of a dns-json answer, skipping CNAMEs. */
    internal fun parseA(json: String): String? {
        val answers = JSONObject(json).optJSONArray("Answer") ?: return null
        for (i in 0 until answers.length()) {
            val a = answers.getJSONObject(i)
            if (a.optInt("type") == 1) return a.optString("data").takeIf { it.isNotBlank() }
        }
        return null
    }
}
