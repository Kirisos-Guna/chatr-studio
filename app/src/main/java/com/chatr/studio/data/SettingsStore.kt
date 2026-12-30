package com.chatr.studio.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class SettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("chatr_studio_prefs", Context.MODE_PRIVATE)

    fun load(): AppSettings {
        return AppSettings(
            themeMode = prefs.getString("theme_mode", "dark") ?: "dark",
            memoryEnabled = prefs.getBoolean("memory_enabled", true),
            autoOptimize = prefs.getBoolean("auto_optimize", true),
            aspectRatio = prefs.getString("aspect_ratio", "1:1") ?: "1:1",
            model = prefs.getString("model", "qwen_2.1_nsfw") ?: "qwen_2.1_nsfw",
            autoRotateProxy = prefs.getBoolean("auto_rotate_proxy", true),
            autoDetectIp = prefs.getBoolean("auto_detect_ip", true),
            preferProxyFirst = prefs.getBoolean("prefer_proxy_first", false),
            proxies = loadProxies(),
            duckReasoning = prefs.getBoolean("duck_reasoning", false),
            duckWebSearch = prefs.getBoolean("duck_web_search", false),
            duckCreateImage = prefs.getBoolean("duck_create_image", false),
            duckCustomTone = prefs.getString("duck_custom_tone", "Default") ?: "Default",
            duckCustomLength = prefs.getString("duck_custom_length", "Default") ?: "Default",
            duckCustomInstructions = prefs.getString("duck_custom_instructions", "") ?: ""
        )
    }

    fun save(settings: AppSettings) {
        prefs.edit()
            .putString("theme_mode", settings.themeMode)
            .putBoolean("memory_enabled", settings.memoryEnabled)
            .putBoolean("auto_optimize", settings.autoOptimize)
            .putString("aspect_ratio", settings.aspectRatio)
            .putString("model", settings.model)
            .putBoolean("auto_rotate_proxy", settings.autoRotateProxy)
            .putBoolean("auto_detect_ip", settings.autoDetectIp)
            .putBoolean("prefer_proxy_first", settings.preferProxyFirst)
            .putString("proxies_json", proxiesToJson(settings.proxies))
            .putBoolean("duck_reasoning", settings.duckReasoning)
            .putBoolean("duck_web_search", settings.duckWebSearch)
            .putBoolean("duck_create_image", settings.duckCreateImage)
            .putString("duck_custom_tone", settings.duckCustomTone)
            .putString("duck_custom_length", settings.duckCustomLength)
            .putString("duck_custom_instructions", settings.duckCustomInstructions)
            .apply()
    }

    fun saveProxies(proxies: List<ProxyNode>) {
        prefs.edit().putString("proxies_json", proxiesToJson(proxies)).apply()
    }

    fun getOrCreateInstallId(): String {
        val existing = prefs.getString("install_id", null)
        if (!existing.isNullOrBlank()) return existing
        val created = java.util.UUID.randomUUID().toString()
        prefs.edit().putString("install_id", created).apply()
        return created
    }

    fun loadProxyLedgerRaw(): String = prefs.getString("proxy_ledger", "") ?: ""
    fun saveProxyLedgerRaw(raw: String) {
        prefs.edit().putString("proxy_ledger", raw).apply()
    }

    // Separate ledger for the Duck.ai backend — Duck's quota is per-IP too, but verified against a
    // different oracle (duck.ai /duckchat/v1/status), so exhaustion windows never mix with Chatr's.
    fun loadDuckProxyLedgerRaw(): String = prefs.getString("duck_proxy_ledger", "") ?: ""
    fun saveDuckProxyLedgerRaw(raw: String) {
        prefs.edit().putString("duck_proxy_ledger", raw).apply()
    }

    private fun loadProxies(): List<ProxyNode> {
        val raw = prefs.getString("proxies_json", "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        ProxyNode(
                            id = o.optString("id"),
                            host = o.optString("host"),
                            port = o.optInt("port"),
                            type = runCatching { ProxyType.valueOf(o.optString("type", "HTTP")) }.getOrDefault(ProxyType.HTTP),
                            username = o.optString("username", ""),
                            password = o.optString("password", ""),
                            label = o.optString("label", ""),
                            lastOk = if (o.isNull("lastOk")) null else o.optBoolean("lastOk"),
                            latencyMs = o.optLong("latencyMs", 0L),
                            exitIp = o.optString("exitIp", "")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun proxiesToJson(list: List<ProxyNode>): String {
        val arr = JSONArray()
        for (p in list) {
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("host", p.host)
                    .put("port", p.port)
                    .put("type", p.type.name)
                    .put("username", p.username)
                    .put("password", p.password)
                    .put("label", p.label)
                    .put("lastOk", p.lastOk ?: JSONObject.NULL)
                    .put("latencyMs", p.latencyMs)
                    .put("exitIp", p.exitIp)
            )
        }
        return arr.toString()
    }
}
