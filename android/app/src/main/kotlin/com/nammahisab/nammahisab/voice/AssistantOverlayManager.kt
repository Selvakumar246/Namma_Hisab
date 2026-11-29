package com.nammahisab.nammahisab.voice

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Shared UI factory & live waveform controller used by both WindowManager
 * AssistantOverlayManager (unlocked screens) and LockscreenAssistantActivity (lockscreen).
 */
class AssistantBottomCardView(
    context: Context,
    keyword: String,
    initialStatus: String,
    initialTranscript: String,
    initialResponse: String,
    similarityScore: Float?,
    private val onClose: () -> Unit,
    private val onPinSubmit: (String) -> Unit
) : LinearLayout(context) {
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()

    private val statusView: TextView
    private val badgeView: TextView
    private val transcriptView: TextView
    private val responseView: TextView
    private val waveBars = mutableListOf<View>()
    private val pinSection: LinearLayout
    private val pinDotsView: TextView
    private var pinBuffer = StringBuilder()

    init {
        orientation = VERTICAL
        setPadding(dp(12f), dp(8f), dp(12f), dp(16f))

        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#121212"))
                setStroke(dp(1.5f), Color.parseColor("#00E676"))
                cornerRadius = 24f * density
            }
            setPadding(dp(20f), dp(16f), dp(20f), dp(20f))
            isClickable = true
        }

        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val micDot = ImageView(context).apply {
            setImageResource(android.R.drawable.ic_btn_speak_now)
            setColorFilter(Color.parseColor("#00E676"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#122B1E"))
                setStroke(dp(1f), Color.parseColor("#00E676"))
            }
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            layoutParams = LayoutParams(dp(36f), dp(36f))
        }

        val titleCol = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12f)
            }
        }

        val brandText = TextView(context).apply {
            text = "NammaHisab • $keyword"
            setTextColor(Color.parseColor("#00E676"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(typeface, Typeface.BOLD)
        }

        badgeView = TextView(context).apply {
            text = if (similarityScore != null && similarityScore >= 0f) {
                "Owner Voice-Lock (${String.format("%.2f", similarityScore)})"
            } else {
                "Owner Voice-Lock Active"
            }
            setTextColor(Color.parseColor("#9CA3AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        }
        titleCol.addView(brandText)
        titleCol.addView(badgeView)

        val closeBtn = TextView(context).apply {
            text = "✕"
            setTextColor(Color.parseColor("#D1D5DB"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#1F2937"))
            }
            layoutParams = LayoutParams(dp(32f), dp(32f))
            setOnClickListener { onClose() }
        }

        headerRow.addView(micDot)
        headerRow.addView(titleCol)
        headerRow.addView(closeBtn)

        statusView = TextView(context).apply {
            text = initialStatus
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(14f), 0, dp(4f))
        }

        transcriptView = TextView(context).apply {
            text = initialTranscript
            setTextColor(Color.parseColor("#E5E7EB"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setPadding(0, 0, 0, dp(6f))
        }

        responseView = TextView(context).apply {
            text = initialResponse
            setTextColor(Color.parseColor("#00E676"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            visibility = if (initialResponse.isBlank()) GONE else VISIBLE
            setPadding(0, 0, 0, dp(8f))
        }

        // Real-time RMS waveform row
        val waveRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(28f)).apply {
                topMargin = dp(6f)
            }
        }
        for (i in 0 until 12) {
            val bar = View(context).apply {
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#00E676"))
                    cornerRadius = 3f * density
                }
                layoutParams = LayoutParams(dp(5f), dp(8f)).apply {
                    marginStart = dp(3f)
                    marginEnd = dp(3f)
                }
            }
            waveBars.add(bar)
            waveRow.addView(bar)
        }

        // 4-digit Owner PIN pad (shown only for PIN-guarded delete/clear commands)
        pinSection = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = GONE
            setPadding(0, dp(12f), 0, 0)
        }

        pinDotsView = TextView(context).apply {
            text = "• • • •"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
            setPadding(0, dp(4f), 0, dp(10f))
        }

        val grid = GridLayout(context).apply {
            columnCount = 3
            rowCount = 4
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "CLR", "0", "OK")
        for (key in keys) {
            val btn = TextView(context).apply {
                text = key
                setTextColor(if (key == "OK") Color.BLACK else Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    setColor(if (key == "OK") Color.parseColor("#00E676") else Color.parseColor("#1F2937"))
                    cornerRadius = 10f * density
                }
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    height = dp(42f)
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(dp(4f), dp(4f), dp(4f), dp(4f))
                }
                setOnClickListener { handlePinKey(key) }
            }
            grid.addView(btn)
        }
        pinSection.addView(pinDotsView)
        pinSection.addView(grid)

        card.addView(headerRow)
        card.addView(statusView)
        card.addView(transcriptView)
        card.addView(responseView)
        card.addView(waveRow)
        card.addView(pinSection)
        addView(card)
    }

    private fun handlePinKey(key: String) {
        when (key) {
            "CLR" -> pinBuffer.clear()
            "OK" -> {
                if (pinBuffer.length == 4) {
                    val code = pinBuffer.toString()
                    pinBuffer.clear()
                    pinSection.visibility = GONE
                    onPinSubmit(code)
                }
            }
            else -> {
                if (pinBuffer.length < 4) {
                    pinBuffer.append(key)
                    if (pinBuffer.length == 4) {
                        val code = pinBuffer.toString()
                        pinBuffer.clear()
                        pinSection.visibility = GONE
                        onPinSubmit(code)
                    }
                }
            }
        }
        val filled = pinBuffer.length
        pinDotsView.text = (0 until 4).joinToString(" ") { idx -> if (idx < filled) "●" else "○" }
    }

    fun updateContent(
        statusText: String? = null,
        transcriptText: String? = null,
        responseText: String? = null,
        similarityScore: Float? = null,
        showPinPad: Boolean? = null
    ) {
        if (statusText != null) statusView.text = statusText
        if (transcriptText != null) transcriptView.text = transcriptText
        if (responseText != null) {
            responseView.text = responseText
            responseView.visibility = if (responseText.isBlank()) GONE else VISIBLE
        }
        if (similarityScore != null && similarityScore >= 0f) {
            badgeView.text = "Owner Voice-Lock (${String.format("%.2f", similarityScore)})"
        }
        if (showPinPad != null) {
            pinSection.visibility = if (showPinPad) VISIBLE else GONE
            if (showPinPad) {
                pinBuffer.clear()
                pinDotsView.text = "○ ○ ○ ○"
            }
        }
    }

    fun updateWaveLevel(level: Float) {
        val weights = floatArrayOf(0.35f, 0.55f, 0.80f, 1.0f, 0.70f, 0.95f, 0.85f, 0.65f, 1.0f, 0.75f, 0.50f, 0.35f)
        val clamped = level.coerceIn(0f, 1f)
        for (i in waveBars.indices) {
            val hDp = 6f + clamped * weights[i] * 20f
            val lp = waveBars[i].layoutParams
            lp.height = dp(hDp)
            waveBars[i].layoutParams = lp
        }
    }
}

/**
 * Native WindowManager overlay (TYPE_APPLICATION_OVERLAY) used when the device is unlocked
 * (home screen or over any other app).
 */
class AssistantOverlayManager(private val context: Context) {
    companion object {
        private const val TAG = "AssistantOverlay"
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var cardView: AssistantBottomCardView? = null
    private var currentParams: WindowManager.LayoutParams? = null
    private var pinSubmitCallback: ((String) -> Unit)? = null
    private var closeCallback: (() -> Unit)? = null

    fun canDrawOverlays(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
    }

    @Suppress("DEPRECATION")
    fun wakeScreenBriefly(durationMs: Long = 20000L) {
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isInteractive) {
                val lock = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "NammaHisab::AssistantOverlayWake"
                )
                lock.acquire(durationMs)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "wakeScreenBriefly failed", t)
        }
    }

    fun show(
        keyword: String,
        statusText: String,
        transcriptText: String,
        responseText: String = "",
        similarityScore: Float? = null,
        onPinSubmit: (String) -> Unit = {},
        onDismissedByUser: () -> Unit = {}
    ): Boolean {
        if (!canDrawOverlays()) {
            Log.w(TAG, "SYSTEM_ALERT_WINDOW not granted")
            return false
        }
        pinSubmitCallback = onPinSubmit
        closeCallback = onDismissedByUser

        mainHandler.post {
            mainHandler.removeCallbacksAndMessages(null)
            removeInternal()

            val card = AssistantBottomCardView(
                context = context,
                keyword = keyword,
                initialStatus = statusText,
                initialTranscript = transcriptText,
                initialResponse = responseText,
                similarityScore = similarityScore,
                onClose = {
                    closeCallback?.invoke()
                    dismiss()
                },
                onPinSubmit = { pin -> pinSubmitCallback?.invoke(pin) }
            )

            val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
            }

            @Suppress("DEPRECATION")
            val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                layoutType,
                flags,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM
            }

            try {
                windowManager.addView(card, params)
                cardView = card
                currentParams = params
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to attach WindowManager overlay", t)
            }
        }
        return true
    }

    fun update(
        statusText: String? = null,
        transcriptText: String? = null,
        responseText: String? = null,
        similarityScore: Float? = null,
        showPinPad: Boolean? = null
    ) {
        mainHandler.post {
            val view = cardView ?: return@post
            view.updateContent(statusText, transcriptText, responseText, similarityScore, showPinPad)
            if (showPinPad != null) {
                val p = currentParams ?: return@post
                if (showPinPad) {
                    p.flags = p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
                } else {
                    p.flags = p.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                }
                try {
                    windowManager.updateViewLayout(view, p)
                } catch (_: Throwable) {
                }
            }
        }
    }

    fun updateWaveLevel(level: Float) {
        mainHandler.post {
            cardView?.updateWaveLevel(level)
        }
    }

    fun cancelAutoDismiss() {
        mainHandler.post {
            mainHandler.removeCallbacksAndMessages(null)
        }
    }

    fun scheduleAutoDismiss(delayMs: Long = 4000L) {
        mainHandler.post {
            mainHandler.removeCallbacksAndMessages(null)
            mainHandler.postDelayed({ removeInternal() }, delayMs)
        }
    }

    fun dismiss() {
        mainHandler.post {
            mainHandler.removeCallbacksAndMessages(null)
            removeInternal()
        }
    }

    private fun removeInternal() {
        try {
            cardView?.let { windowManager.removeView(it) }
        } catch (_: Throwable) {
        }
        cardView = null
        currentParams = null
    }
}
