package com.chatr.studio.engine

import kotlin.random.Random

/**
 * Deterministic per-install proxy candidate sharding.
 * Each install gets its own shard (default 32 shards) of the global proxy pool, which it probes FIRST.
 * Different users therefore select different proxy IPs with minimal overlap, while fallback to the
 * remaining shards guarantees nobody ever runs out of candidates.
 */
object ProxySharding {
    const val DEFAULT_SHARDS = 32

    fun myShard(installId: String, shardCount: Int = DEFAULT_SHARDS): Int {
        if (shardCount <= 1) return 0
        val h = installId.hashCode()
        return (h and 0x7fffffff) % shardCount
    }

    fun shardOf(candidateKey: String, shardCount: Int = DEFAULT_SHARDS): Int {
        if (shardCount <= 1) return 0
        // Spread hash better than raw String.hashCode low bits on sequential IPs/ports
        var h = candidateKey.hashCode()
        h = h xor (h ushr 16)
        h *= 0x85ebca6b.toInt()
        h = h xor (h ushr 13)
        return (h and 0x7fffffff) % shardCount
    }

    /**
     * Returns ALL candidates: those in this install's preferred shard first (shuffled among themselves),
     * then the remaining shards (also shuffled) as fallback.
     */
    fun orderedCandidatesForInstall(
        installId: String,
        allCandidates: List<String>,
        shardCount: Int = DEFAULT_SHARDS,
        seed: Long = System.nanoTime()
    ): List<String> {
        val myS = myShard(installId, shardCount)
        val rng = Random(seed)
        val own = ArrayList<String>()
        val rest = ArrayList<String>()
        for (c in allCandidates) {
            if (shardOf(c, shardCount) == myS) own.add(c) else rest.add(c)
        }
        return own.shuffled(rng) + rest.shuffled(rng)
    }
}
