package vn.vilosubpro.overlay

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView

/**
 * User-controlled subtitle overlay. Requires ACTION_MANAGE_OVERLAY_PERMISSION.
 * The app must explicitly start/stop this service; it does not capture screen content.
 */
class SubtitleOverlayService : Service() {
    companion object {
        const val ACTION_SHOW = "vn.vilosubpro.overlay.SHOW"
        const val ACTION_HIDE = "vn.vilosubpro.overlay.HIDE"
        const val EXTRA_TEXT = "subtitle_text"
    }

    private var windowManager: WindowManager? = null
    private var subtitleView: TextView? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> {
                removeOverlay()
                stopSelf()
            }
            ACTION_SHOW -> showOverlay(intent.getStringExtra(EXTRA_TEXT).orEmpty())
        }
        return START_NOT_STICKY
    }

    private fun showOverlay(text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !android.provider.Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        val existing = subtitleView
        if (existing != null) {
            existing.text = text
            return
        }

        val view = TextView(this).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(24, 14, 24, 14)
            setBackgroundColor(0xCC11131A.toInt())
            maxLines = 4
        }

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = 90
        }

        try {
            windowManager?.addView(view, params)
            subtitleView = view
        } catch (_: Exception) {
            stopSelf()
        }
    }

    private fun removeOverlay() {
        val view = subtitleView ?: return
        try { windowManager?.removeView(view) } catch (_: Exception) {}
        subtitleView = null
    }

    override fun onDestroy() {
        removeOverlay()
        super.onDestroy()
    }
}
