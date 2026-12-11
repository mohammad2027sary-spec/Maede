package com.maedeh.call

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.min

/**
 * پروتکل (JSON روی WebSocket، آدرس: wss://host/ws/<room>):
 *   offer {sdp} | answer {sdp} | ice {sdpMid, sdpMLineIndex, candidate}
 * فقط همین پیام‌های استاندارد فرستاده می‌شود (بدون فیلد اضافه)؛ پیام‌های ناشناس سرور نادیده گرفته می‌شود.
 * همهٔ callbackها روی main thread صدا زده می‌شوند.
 */
class SignalingClient(
    private val wsUrl: String,
    private val room: String,
    private val listener: Listener
) {
    interface Listener {
        fun onSignalingOpen()
        fun onSignalingClosed()
        fun onOffer(sdp: String)
        fun onAnswer(sdp: String)
        fun onIce(sdpMid: String?, sdpMLineIndex: Int, candidate: String)
        fun onPeerLeft()
    }

    private val client = OkHttpClient.Builder()
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    private val main = Handler(Looper.getMainLooper())

    @Volatile private var ws: WebSocket? = null
    @Volatile private var closedByUser = false
    @Volatile private var generation = 0
    private var retry = 0

    fun connect() {
        closedByUser = false
        val gen = ++generation
        val req = Request.Builder().url("${wsUrl.trimEnd('/')}/ws/$room").build()

        ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (gen != generation) return
                retry = 0
                main.post { if (!closedByUser) listener.onSignalingOpen() }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (gen != generation) return
                handle(text)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost(gen)

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = lost(gen)
        })
    }

    private fun lost(gen: Int) {
        if (gen != generation || closedByUser) return
        main.post { if (!closedByUser) listener.onSignalingClosed() }
        scheduleReconnect()
    }

    private fun scheduleReconnect() {
        if (closedByUser) return
        val delay = min(30_000L, 1000L * (1 shl min(retry, 5)))
        retry++
        main.postDelayed({ if (!closedByUser) connect() }, delay)
    }

    private fun handle(text: String) {
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return
        main.post {
            if (closedByUser) return@post
            runCatching {
                when (o.optString("type")) {
                    "offer"  -> listener.onOffer(o.getString("sdp"))
                    "answer" -> listener.onAnswer(o.getString("sdp"))
                    "ice"    -> listener.onIce(
                        o.optString("sdpMid").ifEmpty { null },
                        o.optInt("sdpMLineIndex"),
                        o.getString("candidate")
                    )
                    "peer-left", "hangup" -> listener.onPeerLeft()
                    else -> Unit
                }
            }
        }
    }

    fun sendOffer(sdp: String) = send("offer", "sdp" to sdp)
    fun sendAnswer(sdp: String) = send("answer", "sdp" to sdp)
    fun sendIce(sdpMid: String?, idx: Int, candidate: String) =
        send("ice", "sdpMid" to (sdpMid ?: ""), "sdpMLineIndex" to idx, "candidate" to candidate)

    private fun send(type: String, vararg extra: Pair<String, Any>): Boolean {
        val o = JSONObject().put("type", type)
        extra.forEach { o.put(it.first, it.second) }
        return ws?.send(o.toString()) ?: false
    }

    fun close() {
        closedByUser = true
        generation++
        main.removeCallbacksAndMessages(null)
        ws?.close(1000, "bye")
        ws = null
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }
}
