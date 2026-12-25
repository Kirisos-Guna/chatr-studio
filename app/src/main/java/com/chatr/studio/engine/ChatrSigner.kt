package com.chatr.studio.engine

import java.security.MessageDigest

/**
 * Native Kotlin port of Chatr's request signer (verified live against /api/playground endpoints).
 * s = SHA256("x" + sorted key+value pairs + MD5("socialbook")).substring(3, 20)
 */
object ChatrSigner {
    private val saltHex: String by lazy {
        md5Hex("socialbook".toByteArray(Charsets.UTF_8))
    }

    fun signString(s: String): String = sha256Hex(s.toByteArray(Charsets.UTF_8)).substring(3, 20)

    fun signParams(params: Map<String, Any?>): String {
        val keys = params.keys.filter { params[it] != null }.sorted()
        val sb = StringBuilder("x")
        for (k in keys) {
            sb.append(k).append(jsToString(params[k]))
        }
        return signString(sb.toString() + saltHex)
    }

    private fun jsToString(v: Any?): String = when (v) {
        null -> "null"
        is Boolean -> v.toString()
        is Long -> v.toString()
        is Int -> v.toString()
        is Double -> if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
        is List<*> -> v.joinToString(",") { jsToString(it) }
        else -> v.toString()
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun md5Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
}
