package com.nammahisab.nammahisab.voice

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout

/**
 * Transparent lockscreen overlay Activity launched when the device is locked or screen is off,
 * since Android restricts TYPE_APPLICATION_OVERLAY windows behind secure lockscreens.
 */
class LockscreenAssistantActivity : Activity() {
    companion object {
        const val EXTRA_KEYWORD = "extra_keyword"
        const val EXTRA_STATUS = "extra_status"
        const val EXTRA_TRANSCRIPT = "extra_transcript"
        const val EXTRA_SCORE = "extra_score"
    }

    private lateinit var cardView: AssistantBottomCardView
    private val handler = Handler(Looper.getMainLooper())

    private val busListener: (Map<String, Any?>) -> Unit = { event ->
        runOnUiThread { handleEvent(event) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

        val keyword = intent.getStringExtra(EXTRA_KEYWORD) ?: "Hey Hisab"
        val status = intent.getStringExtra(EXTRA_STATUS) ?: "Yes? Listening..."
        val transcript = intent.getStringExtra(EXTRA_TRANSCRIPT) ?: "Speak your command..."
        val score = intent.getFloatExtra(EXTRA_SCORE, -1f).let { if (it >= 0f) it else null }

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#66000000"))
            setOnClickListener { dismissSelf() }
        }

        cardView = AssistantBottomCardView(
            context = this,
            keyword = keyword,
            initialStatus = status,
            initialTranscript = transcript,
            initialResponse = "",
            similarityScore = score,
            onClose = { dismissSelf() },
            onPinSubmit = { pin ->
                val intent = Intent(this, WakeWordForegroundService::class.java).apply {
                    action = WakeWordForegroundService.ACTION_VERIFY_PIN
                    putExtra(WakeWordForegroundService.EXTRA_PIN, pin)
                }
                startService(intent)
            }
        )

        root.addView(
            cardView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )
        setContentView(root)
        VoiceEventBus.register(busListener)
    }

    private fun handleEvent(event: Map<String, Any?>) {
        when (event["type"]) {
            "mic_telemetry" -> {
                val lvl = (event["level"] as? Number)?.toFloat() ?: 0f
                cardView.updateWaveLevel(lvl)
            }
            "overlay_update" -> {
                val status = event["status"] as? String
                val transcript = event["transcript"] as? String
                val response = event["response"] as? String
                val score = (event["score"] as? Number)?.toFloat()
                val showPin = event["requiresPin"] as? Boolean
                handler.removeCallbacksAndMessages(null)
                cardView.updateContent(status, transcript, response, score, showPin)
            }
            "overlay_schedule_dismiss" -> {
                val delayMs = (event["delayMs"] as? Number)?.toLong() ?: 4000L
                handler.removeCallbacksAndMessages(null)
                handler.postDelayed({ dismissSelf() }, delayMs)
            }
            "overlay_dismiss" -> {
                dismissSelf()
            }
        }
    }

    private fun dismissSelf() {
        handler.removeCallbacksAndMessages(null)
        if (!isFinishing) {
            finish()
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        VoiceEventBus.unregister(busListener)
        super.onDestroy()
    }
}
