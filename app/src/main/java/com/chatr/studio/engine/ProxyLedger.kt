package com.chatr.studio.engine

/**
 * Pure Kotlin persistent ledger of proxy exit capacity observed over time.
 * Uses plain delimited encoding (';' between records, '|' between fields — safe for host:port keys)
 * so it has zero org.json dependency and is 100% JVM-unit-testable.
 */
class ProxyLedger(private val serializedProvider: () -> String, private val writer: (String) -> Unit) {

    data class Entry(
        val address: String,          // host:port
        val remaining: Int,           // last known remaining (>0), 0 when exhausted
        val resetAt: Long,            // server trial_reset_at for current exhausted window (0 if unknown)
        val exhaustedUntil: Long,     // epoch ms until which this IP is considered capped (0 if not exhausted)
        val updatedAt: Long
    )

    private val map = HashMap<String, Entry>()
    private val lock = Any()

    init {
        loadFromString(serializedProvider())
    }

    private fun loadFromString(raw: String) {
        synchronized(lock) {
            map.clear()
            if (raw.isBlank()) return
            for (rec in raw.split(';')) {
                val parts = rec.split('|')
                if (parts.size != 5) continue
                val addr = parts[0]
                val rem = parts[1].toIntOrNull() ?: continue
                val reset = parts[2].toLongOrNull() ?: continue
                val exUntil = parts[3].toLongOrNull() ?: continue
                val upd = parts[4].toLongOrNull() ?: continue
                if (addr.isNotBlank()) map[addr] = Entry(addr, rem, reset, exUntil, upd)
            }
        }
    }

    private fun persistLocked(now: Long) {
        // Prune stale entries using the same clock reference as recorded timestamps.
        val keep = map.values
            .filter { it.exhaustedUntil > now || now - it.updatedAt < 20 * 60 * 1000L }
            .sortedByDescending { it.updatedAt }
            .take(500)
        map.clear()
        keep.forEach { map[it.address] = it }
        val out = StringBuilder()
        for (e in map.values) {
            if (out.isNotEmpty()) out.append(';')
            out.append(e.address).append('|').append(e.remaining).append('|')
                .append(e.resetAt).append('|').append(e.exhaustedUntil).append('|').append(e.updatedAt)
        }
        writer(out.toString())
    }

    fun record(address: String, remaining: Int?, resetAt: Long?, now: Long = System.currentTimeMillis()) {
        if (address.isBlank() || remaining == null) return
        synchronized(lock) {
            val prev = map[address]
            val effectiveReset = resetAt ?: prev?.resetAt ?: 0L
            val exhaustedUntil = when {
                remaining <= 0 -> if (effectiveReset > now) effectiveReset else now + 60 * 60 * 1000L
                else -> 0L
            }
            map[address] = Entry(address, maxOf(0, remaining), effectiveReset, exhaustedUntil, now)
            persistLocked(now)
        }
    }

    fun isExhausted(address: String, now: Long = System.currentTimeMillis()): Boolean {
        synchronized(lock) {
            val e = map[address] ?: return false
            return e.exhaustedUntil > now
        }
    }

    fun getRemaining(address: String): Int? = synchronized(lock) { map[address]?.remaining }

    /** Returns up to limit entries that currently have remaining > 0 and are not exhausted, freshest first. */
    fun usableEntries(limit: Int, now: Long = System.currentTimeMillis()): List<Entry> = synchronized(lock) {
        map.values
            .filter { it.remaining > 0 && it.exhaustedUntil <= now && now - it.updatedAt < 30 * 60 * 1000L }
            .sortedByDescending { it.updatedAt }
            .take(limit)
    }

    fun size(): Int = synchronized(lock) { map.size }
}
