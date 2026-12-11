package com.maedeh.call

import android.content.Context
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule

/**
 * یک PeerConnection صوتی. می‌شود چندبار [initPeerConnection] را صدا زد؛
 * هر بار اتصال قبلی بسته و یک اتصال تازه ساخته می‌شود (برای بازیابی بعد از قطعی).
 */
class WebRtcClient(
    context: Context,
    private val iceServers: List<PeerConnection.IceServer>,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onLocalIceCandidate(c: IceCandidate)
        fun onIceConnectionState(s: PeerConnection.IceConnectionState)
    }

    companion object {
        private var initialized = false

        @Synchronized
        private fun ensureInit(ctx: Context) {
            if (initialized) return
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(ctx.applicationContext)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
            )
            initialized = true
        }
    }

    private val adm: JavaAudioDeviceModule
    private val factory: PeerConnectionFactory
    private var pc: PeerConnection? = null
    private var audioSource: AudioSource? = null
    private var localTrack: AudioTrack? = null

    private val pendingIce = mutableListOf<IceCandidate>()
    private var remoteDescriptionSet = false
    private var muted = false

    init {
        ensureInit(context)
        adm = JavaAudioDeviceModule.builder(context.applicationContext).createAudioDeviceModule()
        factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(adm)
            .createPeerConnectionFactory()
    }

    // ------------------------------------------------------------------ peer
    fun initPeerConnection() {
        closePeer()

        val config = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            iceTransportsType = PeerConnection.IceTransportsType.ALL
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        val peer = factory.createPeerConnection(config, observer)
            ?: error("createPeerConnection failed")
        pc = peer

        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
        }
        val source = factory.createAudioSource(constraints)
        val track = factory.createAudioTrack("audio0", source)
        track.setEnabled(!muted)
        audioSource = source
        localTrack = track
        peer.addTrack(track, listOf("stream0"))
    }

    private fun closePeer() {
        pendingIce.clear()
        remoteDescriptionSet = false
        pc?.close(); pc?.dispose(); pc = null
        localTrack?.dispose(); localTrack = null
        audioSource?.dispose(); audioSource = null
    }

    // ------------------------------------------------------------------- sdp
    fun createOffer(onSdp: (String) -> Unit, onErr: (String) -> Unit) {
        val c = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
        }
        val peer = pc ?: return onErr("no peer connection")
        peer.createOffer(object : Sdp() {
            override fun onCreateSuccess(sdp: SessionDescription) {
                peer.setLocalDescription(object : Sdp() {
                    override fun onSetSuccess() = onSdp(sdp.description)
                    override fun onSetFailure(e: String?) = onErr(e ?: "setLocalDescription failed")
                }, sdp)
            }
            override fun onCreateFailure(e: String?) = onErr(e ?: "createOffer failed")
        }, c)
    }

    fun createAnswer(onSdp: (String) -> Unit, onErr: (String) -> Unit) {
        val peer = pc ?: return onErr("no peer connection")
        peer.createAnswer(object : Sdp() {
            override fun onCreateSuccess(sdp: SessionDescription) {
                peer.setLocalDescription(object : Sdp() {
                    override fun onSetSuccess() = onSdp(sdp.description)
                    override fun onSetFailure(e: String?) = onErr(e ?: "setLocalDescription failed")
                }, sdp)
            }
            override fun onCreateFailure(e: String?) = onErr(e ?: "createAnswer failed")
        }, MediaConstraints())
    }

    fun setRemoteOffer(sdp: String, onDone: () -> Unit, onErr: (String) -> Unit) =
        setRemote(SessionDescription.Type.OFFER, sdp, onDone, onErr)

    fun setRemoteAnswer(sdp: String, onDone: () -> Unit = {}, onErr: (String) -> Unit = {}) =
        setRemote(SessionDescription.Type.ANSWER, sdp, onDone, onErr)

    private fun setRemote(
        type: SessionDescription.Type,
        sdp: String,
        onDone: () -> Unit,
        onErr: (String) -> Unit
    ) {
        val peer = pc ?: return onErr("no peer connection")
        peer.setRemoteDescription(object : Sdp() {
            override fun onSetSuccess() {
                remoteDescriptionSet = true
                pendingIce.forEach { peer.addIceCandidate(it) }
                pendingIce.clear()
                onDone()
            }
            override fun onSetFailure(e: String?) = onErr(e ?: "setRemoteDescription failed")
        }, SessionDescription(type, sdp))
    }

    fun addRemoteIce(mid: String?, idx: Int, candidate: String) {
        val ice = IceCandidate(mid ?: "0", idx, candidate)
        // اگر هنوز remote description ست نشده، کاندیدا را نگه می‌داریم
        if (remoteDescriptionSet) pc?.addIceCandidate(ice) else pendingIce += ice
    }

    // ----------------------------------------------------------------- misc
    fun setMuted(value: Boolean) {
        muted = value
        localTrack?.setEnabled(!value)
    }

    fun close() {
        closePeer()
        factory.dispose()
        adm.release()
    }

    private val observer = object : PeerConnection.Observer {
        override fun onSignalingChange(s: PeerConnection.SignalingState) {}
        override fun onIceConnectionChange(s: PeerConnection.IceConnectionState) =
            callbacks.onIceConnectionState(s)
        override fun onIceConnectionReceivingChange(r: Boolean) {}
        override fun onIceGatheringChange(s: PeerConnection.IceGatheringState) {}
        override fun onIceCandidate(c: IceCandidate) = callbacks.onLocalIceCandidate(c)
        override fun onIceCandidatesRemoved(c: Array<IceCandidate>) {}
        override fun onAddStream(s: MediaStream) {}
        override fun onRemoveStream(s: MediaStream) {}
        override fun onDataChannel(d: DataChannel) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(r: RtpReceiver, s: Array<MediaStream>) {}
    }

    private open class Sdp : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(e: String?) {}
        override fun onSetFailure(e: String?) {}
    }
}
