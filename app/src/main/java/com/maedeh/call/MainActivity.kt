package com.maedeh.call

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.animation.AnimationUtils
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import kotlin.random.Random

class MainActivity : AppCompatActivity() {

    private lateinit var callBtn: ImageButton
    private lateinit var hangupBtn: Button
    private lateinit var muteBtn: Button
    private lateinit var speakerBtn: Button
    private lateinit var status: TextView
    private lateinit var quoteView: TextView

    private val quotes by lazy { resources.getStringArray(R.array.love_quotes) }
    private val handler = Handler(Looper.getMainLooper())
    private var quoteIndex = -1
    private val quoteRunnable = object : Runnable {
        override fun run() {
            if (quotes.isNotEmpty()) {
                var next: Int
                do { next = Random.nextInt(quotes.size) } while (quotes.size > 1 && next == quoteIndex)
                quoteIndex = next
                quoteView.text = quotes[next]
            }
            handler.postDelayed(this, 12_000L)   // هر ۱۲ ثانیه یک جملهٔ جدید
        }
    }

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
            if (res[Manifest.permission.RECORD_AUDIO] == true) {
                startCall()
            } else {
                Toast.makeText(this, R.string.need_mic, Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        callBtn    = findViewById(R.id.callButton)
        hangupBtn  = findViewById(R.id.hangupButton)
        muteBtn    = findViewById(R.id.muteButton)
        speakerBtn = findViewById(R.id.speakerButton)
        status     = findViewById(R.id.statusText)
        quoteView  = findViewById(R.id.loveQuote)

        callBtn.setOnClickListener { startCall() }
        hangupBtn.setOnClickListener { CallService.stop(this); resetUi() }

        muteBtn.setOnClickListener {
            CallService.setMuted(this, !CallService.muted)
            // مقدار سرویس همین الان عوض نشده؛ UI را با مقدار مورد انتظار به‌روز می‌کنیم
            updateToggleLabels(muted = !CallService.muted, speaker = CallService.speaker)
        }
        speakerBtn.setOnClickListener {
            CallService.setSpeaker(this, !CallService.speaker)
            updateToggleLabels(muted = CallService.muted, speaker = !CallService.speaker)
        }
        resetUi()
    }

    override fun onStart() {
        super.onStart()
        CallService.stateListener = { s -> runOnUiThread { render(s) } }
        // برگشت به اپ وسط تماس: وضعیت را بازسازی کن
        CallService.currentState?.let { render(it) }
        updateToggleLabels(CallService.muted, CallService.speaker)
        handler.post(quoteRunnable)
    }

    override fun onStop() {
        super.onStop()
        CallService.stateListener = null
        handler.removeCallbacks(quoteRunnable)
    }

    private fun render(s: CallService.State) {
        when (s) {
            CallService.State.CONNECTING -> {
                status.setText(R.string.status_connecting)
                callBtn.clearAnimation()
                setInCall(true)
            }
            CallService.State.CONNECTED -> {
                status.setText(R.string.status_connected)
                if (callBtn.animation == null) {
                    callBtn.startAnimation(AnimationUtils.loadAnimation(this, R.anim.pulse))
                }
                setInCall(true)
            }
            CallService.State.DISCONNECTED -> {
                status.setText(R.string.status_disconnected)
                callBtn.clearAnimation()
                setInCall(true)
            }
            CallService.State.ENDED -> {
                resetUi()
                status.setText(R.string.status_ended)
            }
        }
    }

    private fun startCall() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
            if (Build.VERSION.SDK_INT >= 31) perms += Manifest.permission.BLUETOOTH_CONNECT
            permLauncher.launch(perms.toTypedArray())
            return
        }
        // فقط یک بار از کاربر می‌خواهیم محدودیت باتری را بردارد
        askIgnoreBatteryOptimizationsOnce()

        CallService.start(this)
        setInCall(true)
        status.setText(R.string.status_connecting)
    }

    private fun setInCall(inCall: Boolean) {
        callBtn.isEnabled = !inCall
        hangupBtn.isEnabled = inCall
        muteBtn.isEnabled = inCall
        speakerBtn.isEnabled = inCall
    }

    private fun resetUi() {
        callBtn.clearAnimation()
        setInCall(false)
        updateToggleLabels(muted = false, speaker = false)
        if (CallService.currentState == null) status.setText(R.string.status_idle)
    }

    private fun updateToggleLabels(muted: Boolean, speaker: Boolean) {
        muteBtn.setText(if (muted) R.string.unmute_button else R.string.mute_button)
        speakerBtn.setText(if (speaker) R.string.earpiece_button else R.string.speaker_button)
    }

    private fun askIgnoreBatteryOptimizationsOnce() {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        if (prefs.getBoolean("battery_asked", false)) return
        prefs.edit().putBoolean("battery_asked", true).apply()

        val pm = getSystemService(PowerManager::class.java)
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:$packageName"))
                )
            }.onFailure {
                runCatching {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        }
    }
}
