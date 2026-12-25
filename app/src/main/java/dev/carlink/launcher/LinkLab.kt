package dev.carlink.launcher

import dev.caraalink.link.PxcChannel

internal object LinkProbe {
    @Volatile var wheelKey = 0
    @Volatile var night: Boolean? = null
    @Volatile var reverse: Boolean? = null
    @Volatile var mic: Boolean? = null
    @Volatile var calls: Boolean? = null
    private fun flag(obj: org.json.JSONObject, key: String): Boolean? =
        when (obj.opt(key)?.toString()) {
            "true", "1" -> true
            "false", "0" -> false
            else -> null
        }
    @Volatile var channel: PxcChannel? = null


    private var dimensions = ""
    @Synchronized fun attach(source: PxcChannel, w: Int, h: Int) {
        channel = source
        dimensions = """{"displayRotation":1,"width":$w,"height":$h,"enableAccessibility":false,"enableAOAHid":false}"""

    }
    @Synchronized fun detach(source: PxcChannel) {
        if (channel === source) { channel = null; night = null; reverse = null; mic = null; calls = null; wheelKey = 0 }
    }
    @Synchronized fun display() {
        val sent = channel?.sendP2C(0x20020, dimensions.toByteArray()) == true

    }
    fun receive(source: PxcChannel, cmd: Int, body: ByteArray) {
        if ((cmd == 0x10010 || cmd == 0x10200 || cmd == 0x10460) && body.size in 2..131072) runCatching {
            val obj = org.json.JSONObject(String(body, Charsets.UTF_8))
            if (cmd == 0x10010) {
                val config = obj.optJSONObject("carConfig") ?: runCatching { org.json.JSONObject(obj.optString("carConfig")) }.getOrNull() ?: obj
                mic = flag(config,"supportMic") ?: flag(obj,"supportMic")
                calls = flag(config,"supportBTCall") ?: flag(obj,"supportBTCall")
            }

            flag(obj,"night")?.let { night = it }
            flag(obj,"reversing")?.let { reverse = it }
        }
    }
}