package com.chatr.studio.engine

import com.chatr.studio.data.ProxyNode
import com.chatr.studio.data.ProxyType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

/**
 * Automatic, zero-configuration supply of fresh public exit IPs with per-install isolation:
 * - Shards candidate pool per installId so different users probe disjoint slices first.
 * - Records daily quota results in a persistent ProxyLedger (skips exhausted IPs until resetAt).
 * - Seeds warm reserves from ledger on startup and tops up continuously in background.
 */
class ProxyProvisioner(
    private val baseHttp: OkHttpClient,
    private val ledger: ProxyLedger,
    private val installIdProvider: () -> String,
    /** Provider-specific quota oracle. Defaults to Chatr's signed creations endpoint; Duck.ai passes probeDuckQuota. */
    private val quotaProbe: suspend (OkHttpClient, ProxyNode, Long) -> ProxyManager.ProxyQuotaProbe = { c, p, t ->
        ProxyManager.probeChatrQuota(c, p, t)
    }
) {
    companion object {
        private const val TAG = "ProxyProvisioner"
        const val TARGET_RESERVE = 12

        private data class SourceFeed(val url: String, val type: ProxyType)

        private val SOURCE_FEEDS = listOf(
            SourceFeed("https://api.proxyscrape.com/v4/free-proxy-list/get?request=display_proxies&protocol=http&proxy_format=ipport&format=text&timeout=5000", ProxyType.HTTP),
            SourceFeed("https://raw.githubusercontent.com/TheSpeedX/PROXY-List/master/http.txt", ProxyType.HTTP),
            SourceFeed("https://raw.githubusercontent.com/monosans/proxy-list/main/proxies/http.txt", ProxyType.HTTP),
            SourceFeed("https://raw.githubusercontent.com/proxifly/free-proxy-list/main/proxies/protocols/http/data.txt", ProxyType.HTTP),
            SourceFeed("https://raw.githubusercontent.com/TheSpeedX/PROXY-List/master/socks5.txt", ProxyType.SOCKS5),
            SourceFeed("https://raw.githubusercontent.com/monosans/proxy-list/main/proxies/socks5.txt", ProxyType.SOCKS5)
        )

        private const val RAW_LIST_TTL_MS = 8 * 60 * 1000L
        private const val VERIFIED_ENTRY_TTL_MS = 20 * 60 * 1000L
    }

    data class VerifiedProxy(
        val node: ProxyNode,
        val remaining: Int,
        val resetAt: Long?,
        val verifiedAt: Long,
        val latencyMs: Long
    )

    private val reserves = ConcurrentHashMap<String, VerifiedProxy>()
    private val knownBadUntil = ConcurrentHashMap<String, Long>()

    @Volatile private var cachedCandidates: List<ProxyNode> = emptyList()
    @Volatile private var candidatesFetchedAt: Long = 0L

    private val provisionMutex = Mutex()
    val isProvisioning = AtomicBoolean(false)

    init {
        seedFromLedger()
    }

    private fun seedFromLedger() {
        val warm = ledger.usableEntries(TARGET_RESERVE)
        for (e in warm) {
            val node = nodeFromKey(e.address, ProxyType.HTTP) ?: continue
            reserves[e.address] = VerifiedProxy(node, e.remaining, if (e.resetAt > 0) e.resetAt else null, System.currentTimeMillis(), 2000L)
        }
        if (warm.isNotEmpty()) {
            android.util.Log.i(TAG, "Seeded ${warm.size} warm proxy reserves from previous session ledger")
        }
    }

    fun reserveCount(): Int = reserves.size

    private fun nodeFromKey(address: String, fallbackType: ProxyType = ProxyType.HTTP): ProxyNode? {
        val idx = address.lastIndexOf(':')
        if (idx <= 0 || idx == address.length - 1) return null
        val host = address.substring(0, idx)
        val port = address.substring(idx + 1).toIntOrNull() ?: return null
        return ProxyNode(id = address, host = host, port = port, type = fallbackType)
    }

    fun checkoutReserve(excludeIps: Set<String>, excludeAddresses: Set<String>): VerifiedProxy? {
        val now = System.currentTimeMillis()
        val candidates = reserves.values
            .filter { v ->
                val addr = v.node.displayAddress
                addr !in excludeAddresses &&
                    !ledger.isExhausted(addr, now) &&
                    v.verifiedAt > now - VERIFIED_ENTRY_TTL_MS &&
                    (knownBadUntil[addr] ?: 0L) < now
            }
            .sortedBy { it.latencyMs }

        for (v in candidates) {
            val removed = reserves.remove(v.node.displayAddress, v)
            if (removed) return v
        }
        return null
    }

    fun reportProxyOutcome(node: ProxyNode, ok: Boolean) {
        val addr = node.displayAddress
        if (ok) {
            knownBadUntil.remove(addr)
        } else {
            knownBadUntil[addr] = System.currentTimeMillis() + 20 * 60 * 1000L
            reserves.remove(addr)
        }
    }

    fun reportRemaining(node: ProxyNode, remaining: Int?, resetAt: Long?) {
        val addr = node.displayAddress
        ledger.record(addr, remaining, resetAt)
        if (remaining != null && remaining > 0) {
            val existingType = reserves[addr]?.node?.type ?: node.type
            reserves[addr] = VerifiedProxy(node.copy(type = existingType), remaining, resetAt, System.currentTimeMillis(), reserves[addr]?.latencyMs ?: 0L)
        } else {
            reserves.remove(addr)
            knownBadUntil[addr] = System.currentTimeMillis() + 10 * 60 * 1000L
        }
    }

    suspend fun getCandidateNodes(): List<ProxyNode> {
        val now = System.currentTimeMillis()
        if (cachedCandidates.isNotEmpty() && now - candidatesFetchedAt < RAW_LIST_TTL_MS) {
            return cachedCandidates
        }
        val lists = coroutineScope {
            SOURCE_FEEDS.map { feed -> async(Dispatchers.IO) { fetchSource(feed) } }.awaitAll()
        }
        val merged = LinkedHashMap<String, ProxyNode>()
        val maxLen = lists.maxOfOrNull { it.size } ?: 0
        // Interleave HTTP and SOCKS5 feeds so both types are well represented in slices
        for (i in 0 until maxLen) {
            for (list in lists) {
                if (i < list.size) {
                    val n = list[i]
                    merged[n.displayAddress] = n
                }
            }
        }
        if (merged.isNotEmpty()) {
            cachedCandidates = merged.values.toList()
            candidatesFetchedAt = now
        }
        return cachedCandidates
    }

    private fun fetchSource(feed: SourceFeed): List<ProxyNode> {
        return try {
            val client = baseHttp.newBuilder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .callTimeout(15, TimeUnit.SECONDS)
                .build()
            val req = Request.Builder().url(feed.url).header("User-Agent", ProxyManager.UA_MOBILE_CHROME).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val text = resp.body?.string() ?: return emptyList()
                parseCandidateLines(text, feed.type)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseCandidateLines(text: String, type: ProxyType): List<ProxyNode> {
        val out = LinkedHashMap<String, ProxyNode>()
        text.lineSequence().forEach { raw ->
            var line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            line = line.split(Regex("\\s+"))[0]
            val lower = line.lowercase()
            when {
                lower.startsWith("socks5://") || lower.startsWith("socks5h://") -> line = line.substringAfter("://")
                lower.startsWith("socks://") || lower.startsWith("socks4://") -> line = line.substringAfter("://")
                lower.startsWith("http://") || lower.startsWith("https://") -> line = line.substringAfter("://")
            }
            if (line.contains("@")) line = line.substringAfterLast("@")
            line = line.substringBefore("/")
            val clean = line.trim()
            val parts = clean.split(":")
            if (parts.size == 2) {
                val host = parts[0].trim()
                val port = parts[1].trim().toIntOrNull()
                if (host.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}")) && port != null && port in 1..65535) {
                    val node = ProxyNode(id = "$host:$port", host = host, port = port, type = type)
                    out[node.displayAddress] = node
                }
            }
        }
        return out.values.toList()
    }

    suspend fun provisionBatch(targetCount: Int = 10, maxCandidatesPerPass: Int = 900): Int {
        if (!isProvisioning.compareAndSet(false, true)) return 0
        return try {
            provisionMutex.withLock {
                val needed = (targetCount - reserves.size).coerceAtLeast(0)
                if (needed <= 0) return@withLock 0

                val raw = getCandidateNodes()
                if (raw.isEmpty()) return@withLock 0

                val now = System.currentTimeMillis()
                val byAddress = HashMap<String, ProxyNode>()
                val filteredKeys = ArrayList<String>()
                for (n in raw) {
                    val addr = n.displayAddress
                    if (reserves.containsKey(addr)) continue
                    if (ledger.isExhausted(addr, now)) continue
                    if ((knownBadUntil[addr] ?: 0L) >= now) continue
                    byAddress[addr] = n
                    filteredKeys.add(addr)
                }

                // Per-install sharded ordering: install's own 1/32 slice first (shuffled), then rest shuffled.
                val installId = installIdProvider()
                val orderedKeys = ProxySharding.orderedCandidatesForInstall(installId, filteredKeys).take(maxCandidatesPerPass)

                var foundCount = 0
                var index = 0
                val batchSize = 150
                val concurrency = 50

                while (index < orderedKeys.size && foundCount < needed + 4) {
                    val batch = orderedKeys.subList(index, minOf(index + batchSize, orderedKeys.size)).map { byAddress[it]!! }
                    index += batchSize

                    val verifiedInBatch = coroutineScope {
                        val batchLock = Any()
                        var cursor = 0
                        val workers = (0 until minOf(concurrency, batch.size)).map {
                            async(Dispatchers.IO) {
                                val local = mutableListOf<VerifiedProxy>()
                                while (true) {
                                    val i = synchronized(batchLock) {
                                        if (cursor >= batch.size) -1 else cursor++
                                    }
                                    if (i == -1) break
                                    val node = batch[i]
                                    val addr = node.displayAddress
                                    val probe = quotaProbe(baseHttp, node, 3800)
                                    if (probe.ok && probe.remaining != null) {
                                        ledger.record(addr, probe.remaining, probe.resetAt)
                                    }
                                    if (probe.ok && probe.remaining != null && probe.remaining > 0 && probe.latencyMs <= 3500) {
                                        local.add(VerifiedProxy(node, probe.remaining, probe.resetAt, System.currentTimeMillis(), probe.latencyMs))
                                    } else {
                                        knownBadUntil[addr] = System.currentTimeMillis() + 20 * 60 * 1000L
                                    }
                                }
                                local
                            }
                        }
                        workers.awaitAll()
                    }.flatten()

                    for (v in verifiedInBatch) {
                        if (reserves.size < targetCount + 4) {
                            reserves[v.node.displayAddress] = v
                            foundCount++
                        }
                    }
                    android.util.Log.i(TAG, "Provision pass (${typeBreakdown(reserves.values.map { it.node })}): scanned $index/${orderedKeys.size}, reserve size=${reserves.size}")
                }
                android.util.Log.i(TAG, "Provision batch complete: reserve=${reserves.size}")
                foundCount
            }
        } finally {
            isProvisioning.set(false)
        }
    }

    private fun typeBreakdown(nodes: List<ProxyNode>): String {
        val http = nodes.count { it.type == ProxyType.HTTP }
        val socks = nodes.count { it.type == ProxyType.SOCKS5 }
        return "http=$http,socks5=$socks"
    }
}
