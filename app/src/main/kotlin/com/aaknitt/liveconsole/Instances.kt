package com.aaknitt.liveconsole

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** One recorder's Live console: a name to pick it by and the address it is served at. */
data class Instance(val id: String, val name: String, val url: String)

/**
 * The saved instances, kept in the app's preferences. Each instance's layouts live in the console's
 * own browser storage, which Android keeps per address, so every instance has its own set.
 */
class InstanceStore(context: Context) {
    private val prefs = context.getSharedPreferences("liveconsole", Context.MODE_PRIVATE)

    init {
        // The first version kept a single address.
        val old = prefs.getString("url", null)
        if (old != null && !prefs.contains(KEY)) {
            put(listOf(Instance(UUID.randomUUID().toString(), Uri.parse(old).host ?: old, old)))
        }
        prefs.edit().remove("url").apply()
    }

    fun all(): List<Instance> {
        val array = JSONArray(prefs.getString(KEY, "[]"))
        return (0 until array.length()).map {
            val o = array.getJSONObject(it)
            Instance(o.getString("id"), o.getString("name"), o.getString("url"))
        }
    }

    /** Adds [instance], or replaces the one with its id. */
    fun save(instance: Instance) {
        val list = all()
        put(if (list.any { it.id == instance.id }) list.map { if (it.id == instance.id) instance else it } else list + instance)
    }

    fun delete(id: String) = put(all().filter { it.id != id })

    private fun put(list: List<Instance>) {
        val array = JSONArray()
        list.forEach { array.put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url)) }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    companion object {
        private const val KEY = "instances"

        fun newId(): String = UUID.randomUUID().toString()

        /** Fills in a scheme: https for a Tailscale name, http for anything else (a LAN address). */
        fun normalize(raw: String): String? {
            val s = raw.trim()
            if (s.isEmpty() || s.contains(' ')) return null
            val withScheme = when {
                s.startsWith("http://") || s.startsWith("https://") -> s
                s.contains(".ts.net") -> "https://$s"
                else -> "http://$s"
            }
            return if (Uri.parse(withScheme).host.isNullOrEmpty()) null else withScheme
        }
    }
}
