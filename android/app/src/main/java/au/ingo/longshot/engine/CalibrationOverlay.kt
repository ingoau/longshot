package au.ingo.longshot.engine

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import au.ingo.longshot.data.NormPoint
import au.ingo.longshot.data.NormRect
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Full-screen accessibility overlay drawn over the camera app for calibration:
 *  - POINT: "tap where the shutter (or action) is", with a Test button that really taps there.
 *  - REGION: drag a rectangle over the camera preview, or pick the full-screen preset.
 * Accessibility overlays need no "draw over other apps" permission.
 */
class CalibrationOverlay(
    private val service: AccessibilityService,
    private val mode: Mode,
    private val title: String,
    private val onTest: suspend (NormPoint) -> Boolean,
    private val onFinish: (Result?) -> Unit,
) {
    enum class Mode { POINT, REGION }

    sealed class Result {
        data class Point(val point: NormPoint) : Result()
        data class Region(val rect: NormRect) : Result()
    }

    private val wm = service.getSystemService(WindowManager::class.java)
    private val scope = MainScope()
    private val ctx: Context = service
    private lateinit var root: FrameLayout
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var surface: TouchSurface
    private lateinit var panel: LinearLayout
    private lateinit var hint: TextView
    private var panelAtTop = true
    private var shown = false

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    private fun button(text: String, onClick: () -> Unit) = Button(ctx).apply {
        this.text = text
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    fun show() {
        surface = TouchSurface(ctx)
        hint = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            text = if (mode == Mode.POINT) "$title\nTap where it is on screen." else "$title\nDrag a rectangle over the camera preview."
        }
        val buttons = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            if (mode == Mode.POINT) addView(button("Test") { test() })
            if (mode == Mode.REGION) addView(button("Full screen") { surface.selectRect(RectF(0f, 0f, 1f, 1f)) })
            addView(button("Move panel") { movePanel() })
            addView(button("Cancel") { finish(null) })
            addView(button("Save") { save() })
        }
        panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xDD202024.toInt())
            setPadding(dp(16), dp(36), dp(16), dp(12))
            addView(hint)
            addView(buttons)
        }
        root = FrameLayout(ctx).apply {
            addView(surface, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(panel, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        }
        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        wm.addView(root, params)
        shown = true
    }

    private fun movePanel() {
        panelAtTop = !panelAtTop
        (panel.layoutParams as FrameLayout.LayoutParams).gravity = if (panelAtTop) Gravity.TOP else Gravity.BOTTOM
        panel.setPadding(dp(16), if (panelAtTop) dp(36) else dp(12), dp(16), if (panelAtTop) dp(12) else dp(36))
        panel.requestLayout()
    }

    private fun screenSize(): Pair<Float, Float> {
        val dm = ctx.resources.displayMetrics
        val w = root.width.takeIf { it > 0 } ?: dm.widthPixels
        val h = root.height.takeIf { it > 0 } ?: dm.heightPixels
        return w.toFloat() to h.toFloat()
    }

    private fun test() {
        val p = surface.point ?: run { hint.text = "$title\nTap a spot first."; return }
        scope.launch {
            // Let the tap reach the camera app underneath.
            root.alpha = 0f
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            wm.updateViewLayout(root, params)
            delay(250)
            val ok = onTest(p)
            delay(600)
            if (!shown) return@launch
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            wm.updateViewLayout(root, params)
            root.alpha = 1f
            hint.text = if (ok) "$title\nTapped. Did it work? Save, or tap another spot." else "$title\nThe tap was cancelled. Try again."
        }
    }

    private fun save() {
        when (mode) {
            Mode.POINT -> surface.point?.let { finish(Result.Point(it)) } ?: run { hint.text = "$title\nTap a spot first." }
            Mode.REGION -> surface.rect?.let {
                finish(Result.Region(NormRect(it.left, it.top, it.right, it.bottom)))
            } ?: run { hint.text = "$title\nDrag a rectangle first." }
        }
    }

    private fun finish(result: Result?) {
        dismiss()
        onFinish(result)
    }

    fun dismiss() {
        if (!shown) return
        shown = false
        scope.cancel()
        runCatching { wm.removeView(root) }
    }

    /** Draws the chosen point / rectangle (normalised coordinates) and handles touches. */
    @SuppressLint("ViewConstructor")
    private inner class TouchSurface(context: Context) : View(context) {
        var point: NormPoint? = null
        var rect: RectF? = null
        private var dragStart: Pair<Float, Float>? = null
        private val scrim = Paint().apply { color = 0x33000000 }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFF6A00.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        private val fill = Paint().apply { color = 0x33FF6A00 }

        fun selectRect(r: RectF) {
            rect = r
            invalidate()
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val (w, h) = screenSize()
            val nx = (e.rawX / w).coerceIn(0f, 1f)
            val ny = (e.rawY / h).coerceIn(0f, 1f)
            when (mode) {
                Mode.POINT -> if (e.action == MotionEvent.ACTION_UP) {
                    point = NormPoint(nx, ny)
                    hint.text = "$title\nSpot set. Test it, or Save."
                    invalidate()
                }
                Mode.REGION -> when (e.action) {
                    MotionEvent.ACTION_DOWN -> dragStart = nx to ny
                    MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> dragStart?.let { (sx, sy) ->
                        rect = RectF(minOf(sx, nx), minOf(sy, ny), maxOf(sx, nx), maxOf(sy, ny))
                        invalidate()
                    }
                }
            }
            return true
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            canvas.drawRect(0f, 0f, w, h, scrim)
            point?.let {
                val x = it.x * w
                val y = it.y * h
                canvas.drawCircle(x, y, 40f, stroke)
                canvas.drawLine(x - 60, y, x + 60, y, stroke)
                canvas.drawLine(x, y - 60, x, y + 60, stroke)
            }
            rect?.let {
                val r = RectF(it.left * w, it.top * h, it.right * w, it.bottom * h)
                canvas.drawRect(r, fill)
                canvas.drawRect(r, stroke)
            }
        }
    }
}
