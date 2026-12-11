package com.maedeh.call

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection

class CallService : Service(), WebRtcClient.Callbacks, SignalingClient.Listener {

    enum class State { CONNECTING, CONNECTED, DISCONNECTED, ENDED }

    companion object {
        const val ACTION_START   = "com.maedeh.call.START"
        const val ACTION_STOP    = "com.maedeh.call.STOP"
        const val ACTION_MUTE    = "com.maedeh.call.MUTE"
        const val ACTION_SPEAKER = "com.maedeh.call.SPEAKER"
        private const val EXTRA_ON = "on"
        private const val CH_ID = "maedeh_call_channel"
        private const val NOTIF_ID = 1

        /** وضعیت فعلی؛ UI بعد از برگشت به اپ از اینجا بازسازی می‌شود. */
        @Volatile var currentState: State? = null
        @Volatile var muted = false
        @Volatile var speaker = false
        var stateListener: ((State) -> Unit)? = null

        val isActive: Boolean get() = currentState.let { it != null && it != State.ENDED }

        fun start(ctx: Context) {
            val i = Intent(ctx, CallService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(ctx, i)
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, CallService::class.java).setAction(ACTION_STOP))
        }

        fun setMuted(ctx: Context, on: Boolean) {
            ctx.startService(Intent(ctx, CallService::class.java).setAction(ACTION_MUTE).putExtra(EXTRA_ON, on))
        }

        fun setSpeaker(ctx: Context, on: Boolean) {
            ctx.startService(Intent(ctx, CallService::class.java).setAction(ACTION_SPEAKER).putExtra(EXTRA_ON, on))
        }

        private fun buildIceServers(): List<PeerConnection.IceServer> {
            val list = mutableListOf(
                PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
                PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer(),
                // TURN عمومی OpenRelay (ممکن است محدود یا غیرفعال شود؛ TURN شخصی را در gradle.properties بگذار)
                PeerConnection.IceServer.builder("turn:openrelay.metered.ca:80")
                    .setUsername("openrelayproject").setPassword("openrelayproject").createIceServer(),
                PeerConnection.IceServer.builder("turn:openrelay.metered.ca:443")
                    .setUsername("openrelayproject").setPassword("openrelayproject").createIceServer()
            )
            if (BuildConfig.TURN_URL.isNotBlank()) {
                list += PeerConnection.IceServer.builder(BuildConfig.TURN_URL)
                    .setUsername(BuildConfig.TURN_USER).setPassword(BuildConfig.TURN_PASS)
                    .createIceServer()
            }
            return list
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var rtc: WebRtcClient? = null
    private var sig: SignalingClient? = null
    private var net: NetworkMonitor? = null
    private var audio: AudioManager? = null

    private class LocalIce(val mid: String?, val idx: Int, val cand: String)

    private var mediaConnected = false
    private var localOfferPending = false
    private var rehandshakeQueued = false
    private var ended = false

    private var lastOffer: String? = null
    private var lastAnswer: String? = null
    private var lastRemoteOffer: String? = null
    private val localIce = mutableListOf<LocalIce>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                startAsForeground(getString(R.string.notif_connecting))
                startCall()
            }
            ACTION_STOP -> endCall()
            ACTION_MUTE -> {
                muted = intent?.getBooleanExtra(EXTRA_ON, false) ?: false
                rtc?.setMuted(muted)
            }
            ACTION_SPEAKER -> {
                speaker = intent?.getBooleanExtra(EXTRA_ON, false) ?: false
                audio?.isSpeakerphoneOn = speaker
            }
        }
        return START_NOT_STICKY
    }

    private fun startCall() {
        if (rtc != null) return          // تماس در جریان است
        ended = false
        mediaConnected = false
        localOfferPending = false
        lastOffer = null; lastAnswer = null; lastRemoteOffer = null
        localIce.clear()

        audio = getSystemService(AudioManager::class.java).apply {
            mode = AudioManager.MODE_IN_COMMUNICATION
            isSpeakerphoneOn = speaker
        }

        rtc = WebRtcClient(applicationContext, buildIceServers(), this).also {
            it.setMuted(muted)
            it.initPeerConnection()
        }

        // شبکه عوض شد → handshake تازه (بدون بستن تماس از دید کاربر)
        net = NetworkMonitor(applicationContext) { requestRehandshake() }.also { it.start() }

        sig = SignalingClient(BuildConfig.SIGNALING_URL, BuildConfig.ROOM_ID, this).also { it.connect() }
        emit(State.CONNECTING)
    }

    // ------------------------------------------------ handshake / recovery
    // هر دو گوشی «offer» می‌فرستند و تا رسیدن جواب هر ۴ ثانیه همان offer را دوباره می‌فرستند.
    // اگر هر دو همزمان offer بدهند، offer با متن کوچک‌تر برنده است (برای هر دو طرف یکسان است).
    // نقش‌ها و پیام اضافه لازم نیست، پس با هر relay ساده‌ای کار می‌کند.

    private fun startNegotiation() {
        val r = rtc ?: return
        main.removeCallbacks(resendRunnable)
        runCatching { r.initPeerConnection() }
        localIce.clear()
        lastOffer = null
        lastAnswer = null
        lastRemoteOffer = null
        localOfferPending = true
        r.createOffer(
            onSdp = { sdp ->
                main.post {
                    if (ended || !localOfferPending) return@post
                    lastOffer = sdp
                    resendOffer()
                }
            },
            onErr = { }
        )
    }

    private val resendRunnable = Runnable { resendOffer() }

    private fun resendOffer() {
        if (ended || !localOfferPending || mediaConnected) return
        lastOffer?.let { offer ->
            sig?.sendOffer(offer)
            localIce.forEach { sig?.sendIce(it.mid, it.idx, it.cand) }
        }
        main.removeCallbacks(resendRunnable)
        main.postDelayed(resendRunnable, 4000)
    }

    private fun requestRehandshake() {
        if (ended || rehandshakeQueued) return
        rehandshakeQueued = true
        main.postDelayed({
            rehandshakeQueued = false
            if (!ended) startNegotiation()
        }, 1500)
    }

    // ---------------------------------------- SignalingClient.Listener
    override fun onSignalingOpen() {
        if (!mediaConnected) startNegotiation()
    }

    override fun onSignalingClosed() {
        if (!mediaConnected) emit(State.CONNECTING)
    }

    override fun onOffer(sdp: String) {
        val r = rtc ?: return

        // همان offer قبلی دوباره رسیده: فقط جواب و candidateها را دوباره بفرست
        if (sdp == lastRemoteOffer) {
            lastAnswer?.let { sig?.sendAnswer(it) }
            localIce.forEach { sig?.sendIce(it.mid, it.idx, it.cand) }
            return
        }
        // glare: offer ما کوچک‌تر است ← ما برنده‌ایم و offer طرف مقابل را نادیده می‌گیریم
        val mine = lastOffer
        if (localOfferPending && mine != null && mine < sdp) return

        main.removeCallbacks(resendRunnable)
        localOfferPending = false
        runCatching { r.initPeerConnection() }
        localIce.clear()
        lastAnswer = null
        lastRemoteOffer = sdp
        r.setRemoteOffer(
            sdp,
            onDone = {
                r.createAnswer(
                    onSdp = { ans ->
                        main.post {
                            if (ended || lastRemoteOffer != sdp) return@post
                            lastAnswer = ans
                            sig?.sendAnswer(ans)
                            localIce.forEach { sig?.sendIce(it.mid, it.idx, it.cand) }
                        }
                    },
                    onErr = { }
                )
            },
            onErr = { }
        )
    }

    override fun onAnswer(sdp: String) {
        if (!localOfferPending) return          // جواب تکراری
        localOfferPending = false
        main.removeCallbacks(resendRunnable)
        rtc?.setRemoteAnswer(sdp)
    }

    override fun onIce(sdpMid: String?, sdpMLineIndex: Int, candidate: String) {
        rtc?.addRemoteIce(sdpMid, sdpMLineIndex, candidate)
    }

    override fun onPeerLeft() {
        mediaConnected = false
        emit(State.DISCONNECTED)
        requestRehandshake()
    }

    // ------------------------------------------- WebRtcClient.Callbacks
    override fun onLocalIceCandidate(c: IceCandidate) {
        main.post {
            if (ended) return@post
            localIce += LocalIce(c.sdpMid, c.sdpMLineIndex, c.sdp)
            sig?.sendIce(c.sdpMid, c.sdpMLineIndex, c.sdp)
        }
    }

    override fun onIceConnectionState(s: PeerConnection.IceConnectionState) {
        main.post {
            if (ended) return@post
            when (s) {
                PeerConnection.IceConnectionState.CONNECTED,
                PeerConnection.IceConnectionState.COMPLETED -> {
                    mediaConnected = true
                    main.removeCallbacks(resendRunnable)
                    emit(State.CONNECTED)
                }
                PeerConnection.IceConnectionState.DISCONNECTED -> {
                    mediaConnected = false
                    emit(State.DISCONNECTED)
                }
                PeerConnection.IceConnectionState.FAILED -> {
                    mediaConnected = false
                    emit(State.DISCONNECTED)
                    requestRehandshake()
                }
                else -> {}
            }
        }
    }

    // ------------------------------------------------------- lifecycle
    private fun endCall() {
        if (ended) return
        ended = true
        main.removeCallbacksAndMessages(null)
        sig?.close(); sig = null
        net?.stop(); net = null
        runCatching { rtc?.close() }; rtc = null
        audio?.let {
            it.mode = AudioManager.MODE_NORMAL
            it.isSpeakerphoneOn = false
        }
        audio = null
        muted = false
        speaker = false
        emit(State.ENDED)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        endCall()
        super.onDestroy()
    }

    private fun emit(s: State) {
        currentState = s
        stateListener?.invoke(s)
        if (ended && s != State.ENDED) return
        when (s) {
            State.CONNECTED    -> updateNotif(getString(R.string.notif_connected))
            State.DISCONNECTED -> updateNotif(getString(R.string.notif_disconnected))
            State.CONNECTING   -> updateNotif(getString(R.string.notif_connecting))
            State.ENDED        -> {}
        }
    }

    // ---------------------------------------------------- notifications
    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CH_ID, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun startAsForeground(text: String) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotif(text), type)
    }

    private fun updateNotif(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotif(text))
    }

    private fun buildNotif(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val hangup = PendingIntent.getService(
            this, 1, Intent(this, CallService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CH_ID)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_heart)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.hangup_button), hangup)
            .build()
    }
}
