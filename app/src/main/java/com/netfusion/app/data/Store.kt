package com.netfusion.app.data

import android.content.Context
import com.netfusion.app.core.Mode
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*

data class SpeedResult(
    val time: Long, val path: String, val downMbps: Double?, val upMbps: Double?,
    val idleMs: Double?, val loadedMs: Double?, val jitterMs: Double?
)

data class DayUsage(val day: String, val mobile: Long, val other: Long, val down: Long, val up: Long)

/** Local persistence. Nothing here ever leaves the device. */
class Store(context: Context) {
    private val p = context.getSharedPreferences("netfusion", Context.MODE_PRIVATE)

    var persian: Boolean
        get() = p.getBoolean("fa", Locale.getDefault().language == "fa")
        set(v) = p.edit().putBoolean("fa", v).apply()
    var mode: Mode
        get() = runCatching { Mode.valueOf(p.getString("mode", "SMART")!!) }.getOrDefault(Mode.SMART)
        set(v) = p.edit().putString("mode", v.name).apply()
    var host: String
        get() = p.getString("host", "1.1.1.1")!!
        set(v) = p.edit().putString("host", v).apply()
    var intervalSec: Int
        get() = p.getInt("interval", 2)
        set(v) = p.edit().putInt("interval", v).apply()
    var cellular: Boolean
        get() = p.getBoolean("cellular", false)
        set(v) = p.edit().putBoolean("cellular", v).apply()

    /** Carry the tunnel over TCP instead of UDP, for networks that block UDP. */
    var tcp: Boolean
        get() = p.getBoolean("tcp", false)
        set(v) = p.edit().putBoolean("tcp", v).apply()

    /** The Cloudflare IP the route test found to work for [type] ("Wi-Fi", "Cellular"); null = ordinary DNS. */
    fun relayIp(relayHost: String, type: String): String? = p.getString("rip.$relayHost.$type", null)

    fun setRelayIp(relayHost: String, type: String, ip: String?) {
        p.edit().apply { if (ip == null) remove("rip.$relayHost.$type") else putString("rip.$relayHost.$type", ip) }.apply()
    }

    var bondCellular: Boolean
        get() = p.getBoolean("bondCellular", true)
        set(v) = p.edit().putBoolean("bondCellular", v).apply()

    fun results(): List<SpeedResult> = runCatching {
        val a = JSONArray(p.getString("results", "[]"))
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            fun d(k: String) = if (o.has(k)) o.getDouble(k) else null
            SpeedResult(o.getLong("t"), o.getString("p"), d("d"), d("u"), d("i"), d("l"), d("j"))
        }
    }.getOrDefault(emptyList())

    fun addResult(r: SpeedResult) {
        val a = JSONArray()
        (listOf(r) + results()).take(50).forEach {
            a.put(JSONObject().put("t", it.time).put("p", it.path).putOpt("d", it.downMbps)
                .putOpt("u", it.upMbps).putOpt("i", it.idleMs).putOpt("l", it.loadedMs).putOpt("j", it.jitterMs))
        }
        p.edit().putString("results", a.toString()).apply()
    }

    fun usage(): List<DayUsage> = runCatching {
        val o = JSONObject(p.getString("usage", "{}")!!)
        o.keys().asSequence().map {
            val v = o.getJSONArray(it)
            DayUsage(it, v.getLong(0), v.getLong(1), v.optLong(2), v.optLong(3))
        }.sortedByDescending { it.day }.toList()
    }.getOrDefault(emptyList())

    fun addUsage(mobile: Long, other: Long, down: Long, up: Long) {
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val all = (usage().associateBy { it.day }).toMutableMap()
        val old = all[today] ?: DayUsage(today, 0, 0, 0, 0)
        all[today] = DayUsage(today, old.mobile + mobile, old.other + other, old.down + down, old.up + up)
        val o = JSONObject()
        all.values.sortedByDescending { it.day }.take(31).forEach {
            o.put(it.day, JSONArray().put(it.mobile).put(it.other).put(it.down).put(it.up))
        }
        p.edit().putString("usage", o.toString()).apply()
    }

    fun reset() = p.edit().remove("results").remove("usage").apply()
}
