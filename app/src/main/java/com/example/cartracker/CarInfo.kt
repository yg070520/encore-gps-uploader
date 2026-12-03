package com.example.cartracker

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import org.json.JSONObject

/**
 * 车况缓存：接收 CarProbe 的 com.carprobe.CAN_DATA 广播。
 *
 * 广播格式（CarProbe 的 Frida 脚本发出）：
 *   action = com.carprobe.CAN_DATA
 *   extra  = "json" -> {"ts":...,"values":{"can.fuel":16,"can.voltage":12.0,...}}
 *
 * 原始数据来自 CAN 盒子 0x4A 帧：
 *   can.fuel      剩余油量 L
 *   can.voltage   电压 V
 *   can.waterTemp 水温 ℃
 *   can.oilLife   机油寿命 %
 */
object CarInfo {
    const val ACTION = "com.carprobe.CAN_DATA"
    private const val EXTRA_JSON = "json"
    private const val EXTRA_JSON_ALT = "data"

    @Volatile
    private var values: JSONObject? = null

    @Volatile
    private var updatedAtElapsed = 0L

    @Volatile
    private var receivedCount = 0L

    @Volatile
    private var firstLogged = false

    fun onBroadcast(ctx: Context, intent: Intent) {
        val raw = intent.getStringExtra(EXTRA_JSON)
            ?: intent.getStringExtra(EXTRA_JSON_ALT)
            ?: return
        try {
            val root = JSONObject(raw)
            val v = root.optJSONObject("values") ?: root
            values = v
            updatedAtElapsed = SystemClock.elapsedRealtime()
            receivedCount++
            if (!firstLogged) {
                firstLogged = true
                Logger.event(ctx, "CARINFO_FIRST", v.toString())
            }
        } catch (e: Exception) {
            Logger.event(ctx, "CARINFO_BAD", e.toString())
        }
    }

    fun hasData(): Boolean = values != null

    fun received(): Long = receivedCount

    fun ageSeconds(): Long =
        if (updatedAtElapsed == 0L) -1L else (SystemClock.elapsedRealtime() - updatedAtElapsed) / 1000

    /** 5 秒上报用的 JSON；还没收到过数据时返回 null。 */
    fun payload(): String? {
        val v = values ?: return null
        val age = ageSeconds()
        val o = JSONObject()
        o.put("ts", System.currentTimeMillis())
        putInt(o, "oilAge", v, "can.oilLife")
        putDouble(o, "voltage", v, "can.voltage")
        putInt(o, "fuel", v, "can.fuel")
        putInt(o, "waterTemp", v, "can.waterTemp")
        putInt(o, "range", v, "can.range")
        putDouble(o, "mcuBattery", v, "mcu.battery")
        o.put("ageSec", age)
        o.put("stale", age < 0 || age > 30)
        return o.toString()
    }

    private fun putInt(dst: JSONObject, key: String, src: JSONObject, srcKey: String) {
        if (src.has(srcKey) && !src.isNull(srcKey)) {
            dst.put(key, src.optInt(srcKey))
        } else {
            dst.put(key, JSONObject.NULL)
        }
    }

    private fun putDouble(dst: JSONObject, key: String, src: JSONObject, srcKey: String) {
        if (src.has(srcKey) && !src.isNull(srcKey)) {
            dst.put(key, src.optDouble(srcKey))
        } else {
            dst.put(key, JSONObject.NULL)
        }
    }
}
