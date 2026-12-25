package com.chatr.studio.update

object VersionComparator {

    fun parse(version: String): List<Int> {
        val clean = version.trim().removePrefix("v").removePrefix("V").substringBefore("-").substringBefore("+")
        return clean.split(".").map { part ->
            part.trim().toIntOrNull() ?: 0
        }.let { list -> if (list.isEmpty()) listOf(0) else list }
    }

    fun compare(a: String, b: String): Int {
        val pa = parse(a)
        val pb = parse(b)
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    fun isNewer(latest: String, current: String): Boolean = compare(latest, current) > 0
}
