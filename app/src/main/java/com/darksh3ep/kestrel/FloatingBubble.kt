package com.darksh3ep.kestrel

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import kotlin.math.abs

/**
 * Draggable overlay bubble (needs the "Display over other apps" permission).
 * Tap it to show / hide a small popup with the server address.
 */
class FloatingBubble(private val context: Context) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    private var bubble: View? = null
    private var popup: View? = null
    private var url = ""

    private val bubbleParams = params(dp(54), dp(54)).apply {
        x = dp(8)
        y = dp(180)
    }
    private val popupParams = params(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT)

    private fun dp(v: Int) = (v * density).toInt()

    private fun params(w: Int, h: Int) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    fun show(serverUrl: String) {
        url = serverUrl
        if (bubble != null) return
        val v = TextView(context).apply {
            text = "K"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 22f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF4D6BFE.toInt())
                setStroke(dp(2), Color.WHITE)
            }
            setOnTouchListener(DragListener())
        }
        try {
            wm.addView(v, bubbleParams)
            bubble = v
        } catch (e: Exception) {
            // overlay permission missing or revoked – the server keeps running without the bubble
        }
    }

    fun hide() {
        hidePopup()
        bubble?.let { try { wm.removeView(it) } catch (e: IllegalArgumentException) { } }
        bubble = null
    }

    private fun togglePopup() {
        if (popup != null) hidePopup() else showPopup()
    }

    private fun showPopup() {
        val tv = TextView(context).apply {
            text = "Kestrel is running\n$url\nTap to close"
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                setColor(0xF01E1E21.toInt())
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), 0xFF4D6BFE.toInt())
            }
            setOnClickListener { hidePopup() }
        }
        val screenW = context.resources.displayMetrics.widthPixels
        popupParams.x = if (bubbleParams.x > screenW / 2) {
            (bubbleParams.x - dp(230)).coerceAtLeast(dp(4))
        } else {
            bubbleParams.x + dp(60)
        }
        popupParams.y = bubbleParams.y
        try {
            wm.addView(tv, popupParams)
            popup = tv
        } catch (e: Exception) {
        }
    }

    private fun hidePopup() {
        popup?.let { try { wm.removeView(it) } catch (e: IllegalArgumentException) { } }
        popup = null
    }

    private inner class DragListener : View.OnTouchListener {
        private var startX = 0
        private var startY = 0
        private var touchX = 0f
        private var touchY = 0f
        private var moved = false

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = bubbleParams.x
                    startY = bubbleParams.y
                    touchX = e.rawX
                    touchY = e.rawY
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - touchX
                    val dy = e.rawY - touchY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) {
                        moved = true
                        hidePopup()
                    }
                    if (moved) {
                        bubbleParams.x = startX + dx.toInt()
                        bubbleParams.y = startY + dy.toInt()
                        wm.updateViewLayout(v, bubbleParams)
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) togglePopup()
            }
            return true
        }
    }
}
