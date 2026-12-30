package com.chatr.studio.engine

import com.chatr.studio.data.ProxyNode
import com.chatr.studio.data.ProxyType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.UUID
import java.util.concurrent.TimeUnit

object ProxyManager {

    fun parseProxyLine(rawLine: String): ProxyNode? {
        var line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) return null

        var type = ProxyType.HTTP
        val lower = line.lowercase()
        when {
            lower.startsWith("socks5://") || lower.startsWith("socks5h://") -> {
                type = ProxyType.SOCKS5
                line = line.substringAfter("://")
            }
            lower.startsWith("socks4://") || lower.startsWith("socks://") -> {
                type = ProxyType.SOCKS5
                line = line.substringAfter("://")
            }
            lower.startsWith("http://") || lower.startsWith("https://") -> {
                type = ProxyType.HTTP
                line = line.substringAfter("://")
            }
        }

        var username = ""
        var password = ""
        var hostPort = line

        // user:pass@host:port
        if (hostPort.contains("@")) {
            val atIdx = hostPort.lastIndexOf('@')
            val cred = hostPort.substring(0, atIdx)
            hostPort = hostPort.substring(atIdx + 1)
            val colon = cred.indexOf(':')
            if (colon >= 0) {
                username = cred.substring(0, colon)
                password = cred.substring(colon + 1)
            } else {
                username = cred
            }
        } else {
            val parts = hostPort.split(":")
            if (parts.size == 4 && parts[2].isNotBlank()) {
                // ip:port:user:pass format
                hostPort = "${parts[0]}:${parts[1]}"
                username = parts[2]
                password = parts[3]
            }
        }

        // Strip trailing path/whitespace
        hostPort = hostPort.trim().substringBefore("/")
        val lastColon = hostPort.lastIndexOf(':')
        if (lastColon <= 0 || lastColon == hostPort.length - 1) return null

        val host = hostPort.substring(0, lastColon).trim().removePrefix("[").removeSuffix("]")
        val port = hostPort.substring(lastColon + 1).trim().toIntOrNull() ?: return null
        if (host.isBlank() || port !in 1..65535) return null

        return ProxyNode(
            id = UUID.randomUUID().toString(),
            host = host,
            port = port,
            type = type,
            username = username,
            password = password
        )
    }

    fun parseBulk(text: String): List<ProxyNode> {
        val seen = HashSet<String>()
        val out = ArrayList<ProxyNode>()
        text.lineSequence().forEach { line ->
            val p = parseProxyLine(line)
            if (p != null) {
                val key = "${p.type}:${p.host}:${p.port}:${p.username}"
                if (seen.add(key)) out.add(p)
            }
        }
        return out
    }

    fun buildOkHttpProxy(p: ProxyNode): Proxy {
        val javaType = if (p.type == ProxyType.SOCKS5) Proxy.Type.SOCKS else Proxy.Type.HTTP
        return Proxy(javaType, InetSocketAddress(p.host, p.port))
    }

    fun clientFor(base: OkHttpClient, p: ProxyNode?, timeoutMs: Long = 15_000): OkHttpClient {
        val builder = base.newBuilder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs + 3_000, TimeUnit.MILLISECONDS)
        if (p != null) {
            builder.proxy(buildOkHttpProxy(p))
            if (p.hasAuth) {
                builder.proxyAuthenticator { _, response ->
                    val credential = Credentials.basic(p.username, p.password)
                    if (response.request.header("Proxy-Authorization") != null) {
                        null
                    } else {
                        response.request.newBuilder().header("Proxy-Authorization", credential).build()
                    }
                }
            }
        } else {
            builder.proxy(java.net.Proxy.NO_PROXY)
        }
        return builder.build()
    }

    suspend fun fetchExitIp(client: OkHttpClient, timeoutMs: Long = 8000): String? = withContext(Dispatchers.IO) {
        val endpoints = listOf(
            "https://api.ipify.org?format=json",
            "https://api64.ipify.org?format=json"
        )
        for (url in endpoints) {
            try {
                val c = client.newBuilder()
                    .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .build()
                val req = Request.Builder().url(url).header("Cache-Control", "no-cache").build()
                c.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val txt = resp.body?.string().orEmpty()
                        val ip = runCatching { JSONObject(txt).optString("ip", "") }.getOrDefault("")
                        if (ip.isNotBlank()) return@withContext ip
                    }
                }
            } catch (_: Exception) {
                // Try next endpoint
            }
        }
        null
    }

    suspend fun testProxy(baseClient: OkHttpClient, p: ProxyNode, timeoutMs: Long = 6500): ProxyNode {
        val start = System.currentTimeMillis()
        return try {
            val client = clientFor(baseClient, p, timeoutMs)
            val ip = fetchExitIp(client, timeoutMs)
            val elapsed = System.currentTimeMillis() - start
            if (!ip.isNullOrBlank()) {
                p.copy(lastOk = true, latencyMs = elapsed, exitIp = ip)
            } else {
                p.copy(lastOk = false, latencyMs = elapsed)
            }
        } catch (_: Exception) {
            p.copy(lastOk = false, latencyMs = System.currentTimeMillis() - start)
        }
    }

    suspend fun testAllProxies(baseClient: OkHttpClient, proxies: List<ProxyNode>): List<ProxyNode> = coroutineScope {
        proxies.map { p -> async { testProxy(baseClient, p) } }.awaitAll()
    }

    data class ProxyQuotaProbe(
        val ok: Boolean,
        val remaining: Int? = null,
        val resetAt: Long? = null,
        val latencyMs: Long = 0L
    )

    /**
     * Single-request native quota probe through a candidate proxy against Chatr's signed endpoint.
     * Verifies both that the proxy works for HTTPS to thechatr.ai AND that its exit IP still has free quota.
     * Consumes zero generation credits.
     */
    suspend fun probeChatrQuota(
        baseClient: OkHttpClient,
        p: ProxyNode,
        timeoutMs: Long = 4200
    ): ProxyQuotaProbe = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            val ts = System.currentTimeMillis()
            val s = ChatrSigner.signParams(mapOf("ts" to ts))
            val url = "https://thechatr.ai/api/playground/creations?ts=$ts&s=$s"
            val client = clientFor(baseClient, p, timeoutMs).newBuilder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs + 500, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(false)
                .build()
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", UA_MOBILE_CHROME)
                .header("Accept", "application/json, text/plain, */*")
                .header("Cache-Control", "no-cache")
                .header("Connection", "close")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext ProxyQuotaProbe(ok = false, latencyMs = System.currentTimeMillis() - start)
                val body = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(body) }.getOrNull()
                    ?: return@withContext ProxyQuotaProbe(ok = false, latencyMs = System.currentTimeMillis() - start)
                if (!json.has("remaining")) {
                    return@withContext ProxyQuotaProbe(ok = false, latencyMs = System.currentTimeMillis() - start)
                }
                val rem = if (json.isNull("remaining")) null else json.optInt("remaining")
                val resetAt = json.optLong("trial_reset_at", 0L).takeIf { it > 0 }
                ProxyQuotaProbe(
                    ok = rem != null,
                    remaining = rem,
                    resetAt = resetAt,
                    latencyMs = System.currentTimeMillis() - start
                )
            }
        } catch (_: Exception) {
            ProxyQuotaProbe(ok = false, latencyMs = System.currentTimeMillis() - start)
        }
    }

    /**
     * Native Duck.ai route probe: GET /duckchat/v1/status through a candidate proxy.
     * Duck.ai's own status endpoint is the availability oracle the site uses:
     *  - HTTP 200 + statusV2 chat bit clear + no blocked fixed-cost window → this exit IP can chat now
     *  - HTTP 429/418 or statusV2 chat bit set / blocked window → this exit IP is capped (ERR_USER_LIMIT)
     * Consumes zero chat quota. `ok` means the status endpoint answered (even if capped), so the
     * provisioner records the exhaustion window (resetAt) in the ledger.
     */
    suspend fun probeDuckQuota(
        baseClient: OkHttpClient,
        p: ProxyNode,
        timeoutMs: Long = 4200
    ): ProxyQuotaProbe = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            val client = clientFor(baseClient, p, timeoutMs).newBuilder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs + 500, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(false)
                .build()
            val req = Request.Builder()
                .url(DuckRuntime.statusUrl())
                .header("User-Agent", UA_MOBILE_CHROME)
                .header("Accept", "application/json, text/plain, */*")
                .header("x-vqd-accept", "1")
                .header("Cache-Control", "no-store")
                .header("Connection", "close")
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val info = DuckProtocol.parseStatus(resp.code, body)
                ProxyQuotaProbe(
                    ok = true,
                    remaining = if (info.available) 1 else 0,
                    resetAt = info.resetAtMs,
                    latencyMs = System.currentTimeMillis() - start
                )
            }
        } catch (_: Exception) {
            ProxyQuotaProbe(ok = false, latencyMs = System.currentTimeMillis() - start)
        }
    }

    const val UA_MOBILE_CHROME = "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    suspend fun downloadProxyList(baseClient: OkHttpClient, url: String): String = withContext(Dispatchers.IO) {
        val cleanUrl = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
        val client = baseClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
        val req = Request.Builder().url(cleanUrl).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} while downloading proxy list")
            val body = resp.body?.string() ?: throw IllegalStateException("Empty response from URL")
            // Support plain text lists and simple JSON array of strings / objects
            val trimmed = body.trim()
            if (trimmed.startsWith("[")) {
                try {
                    val arr = org.json.JSONArray(trimmed)
                    val lines = StringBuilder()
                    for (i in 0 until arr.length()) {
                        val item = arr.opt(i)
                        when (item) {
                            is String -> lines.append(item).append("\n")
                            is org.json.JSONObject -> {
                                val h = item.optString("ip", item.optString("host", ""))
                                val pt = item.optInt("port", 0)
                                val u = item.optString("username", "")
                                val pw = item.optString("password", "")
                                if (h.isNotBlank() && pt > 0) {
                                    if (u.isNotBlank()) lines.append("http://$u:$pw@$h:$pt\n")
                                    else lines.append("$h:$pt\n")
                                }
                            }
                        }
                    }
                    return@withContext lines.toString()
                } catch (_: Exception) {
                    // fall through to raw text
                }
            }
            body
        }
    }
}
