package com.ywr.waypoint.feature.remote

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.text.InputType
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import com.ywr.waypoint.core.vnc.Keysym
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 远程桌面画布：一张位图 + 视口变换，自己处理触摸 / 鼠标 / 键盘。
 *
 * 触摸（直接点按模式）：
 * - 单指轻点 = 左键单击；单指长按 = 右键单击（有触感反馈）；单指拖动 = 按住左键拖动
 * - 双指捏合 = 缩放（进入自由模式）；双指平移 = 平移画面，画面放得下（没得平移）时当滚轮
 *
 * 外接鼠标按真实按钮 / 悬停 / 滚轮转发；外接键盘的每个键（含修饰键）原样转发。
 * 解码线程只调 [RemoteFrame.invalidate]，这里 postInvalidateOnAnimation，主线程只重绘不重组。
 */
@SuppressLint("ViewConstructor")
class RemoteCanvasView(context: Context) : View(context) {
    val viewport = Viewport()
    val sticky = StickyModifiers()

    /** 缩放模式变了（双指缩放进入自由模式）通知界面更新按钮文字。 */
    var onZoomModeChanged: (ZoomMode) -> Unit = {}

    /** 粘滞修饰键用掉了，通知界面刷新高亮。 */
    var onStickyChanged: () -> Unit = {}

    var canvasColor = Color.BLACK

    var desktop: RemoteDesktop? = null
        set(value) {
            field?.frame?.onInvalidate = null
            field = value
            value?.frame?.onInvalidate = { postInvalidateOnAnimation() }
            generation = -1
            invalidate()
        }

    private var generation = -1
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pointerFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val pointerStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * resources.displayMetrics.density
    }
    private val arrow = Path()

    /** 指针在远端的位置（内容坐标），画本地指针 / 远端指针形状用。 */
    private var pointerX = -1
    private var pointerY = -1
    private var buttons = 0

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        val d = resources.displayMetrics.density
        arrow.apply {
            moveTo(0f, 0f); lineTo(0f, 17f * d); lineTo(4.5f * d, 12.5f * d); lineTo(8f * d, 19f * d)
            lineTo(10.5f * d, 18f * d); lineTo(7f * d, 11.5f * d); lineTo(12.5f * d, 11.5f * d); close()
        }
    }

    // ---------------- 绘制 ----------------

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        viewport.setView(w.toFloat(), h.toFloat())
    }

    override fun onDraw(canvas: Canvas) {
        val t0 = now()
        draw0(canvas)
        lastDrawMs = (now() - t0) / 1e6f
    }

    private fun draw0(canvas: Canvas) {
        canvas.drawColor(canvasColor)
        val frame = desktop?.frame ?: return
        val b = frame.bitmap ?: return
        if (frame.generation != generation || b.width != viewport.contentW || b.height != viewport.contentH) {
            generation = frame.generation
            viewport.setContent(b.width, b.height)
            onZoomModeChanged(viewport.mode)
        }
        val s = viewport.scale
        canvas.save()
        canvas.translate(viewport.offsetX, viewport.offsetY)
        canvas.scale(s, s)
        bitmapPaint.isFilterBitmap = s != 1f
        canvas.drawBitmap(b, 0f, 0f, bitmapPaint)
        val cur = frame.cursor
        if (cur != null && pointerX >= 0) {
            canvas.drawBitmap(cur.bitmap, (pointerX - cur.hotX).toFloat(), (pointerY - cur.hotY).toFloat(), bitmapPaint)
        }
        canvas.restore()
        if (cur == null && desktop?.drawsLocalPointer == true && pointerX >= 0) {
            canvas.save()
            canvas.translate(viewport.toScreenX(pointerX.toFloat()), viewport.toScreenY(pointerY.toFloat()))
            canvas.drawPath(arrow, pointerFill)
            canvas.drawPath(arrow, pointerStroke)
            canvas.restore()
        }
    }

    fun setZoomMode(m: ZoomMode) {
        if (pointerX >= 0 && m == ZoomMode.OneToOne) viewport.setMode(m, pointerX.toFloat(), pointerY.toFloat()) else viewport.setMode(m)
        onZoomModeChanged(viewport.mode)
        invalidate()
    }

    // ---------------- 指针输出 ----------------

    private fun sendPointer(sx: Float, sy: Float, newButtons: Int) {
        val (x, y) = viewport.contentPoint(sx, sy)
        pointerX = x
        pointerY = y
        buttons = newButtons
        desktop?.pointer(x, y, newButtons)
        invalidate()
    }

    private fun click(sx: Float, sy: Float, button: Int) {
        sendPointer(sx, sy, 0)
        sendPointer(sx, sy, button)
        sendPointer(sx, sy, 0)
    }

    private fun wheel(sx: Float, sy: Float, notches: Int, horizontal: Boolean = false) {
        val (x, y) = viewport.contentPoint(sx, sy)
        desktop?.wheel(x, y, notches, horizontal)
    }

    // ---------------- 触摸 ----------------

    private enum class Touch { None, Pending, Drag, LongPressed, Multi }

    private var touch = Touch.None
    private var downX = 0f
    private var downY = 0f
    private var lastFocusX = 0f
    private var lastFocusY = 0f
    private var wheelAccum = 0f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val wheelStep = 40f * resources.displayMetrics.density

    private val longPress = Runnable {
        if (touch == Touch.Pending) {
            touch = Touch.LongPressed
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            click(downX, downY, BUTTON_RIGHT)
        }
    }

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            if (abs(d.scaleFactor - 1f) < 0.001f) return true
            viewport.zoomBy(d.scaleFactor, d.focusX, d.focusY)
            onZoomModeChanged(viewport.mode)
            invalidate()
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.isFromSource(InputDevice.SOURCE_MOUSE)) return mouse(e)
        scaleDetector.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus()
                downX = e.x
                downY = e.y
                touch = Touch.Pending
                postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(longPress)
                if (touch == Touch.Drag) sendPointer(e.getX(0), e.getY(0), 0)
                touch = Touch.Multi
                lastFocusX = focusX(e)
                lastFocusY = focusY(e)
                wheelAccum = 0f
            }
            MotionEvent.ACTION_POINTER_UP -> if (touch == Touch.Multi) {
                // 抬起一根手指后焦点会跳：以剩下的手指重新起算
                val skip = e.actionIndex
                lastFocusX = focusX(e, skip)
                lastFocusY = focusY(e, skip)
            }
            MotionEvent.ACTION_MOVE -> when (touch) {
                Touch.Pending -> if (hypot(e.x - downX, e.y - downY) > slop) {
                    removeCallbacks(longPress)
                    touch = Touch.Drag
                    sendPointer(downX, downY, 0)
                    sendPointer(downX, downY, BUTTON_LEFT)
                    sendPointer(e.x, e.y, BUTTON_LEFT)
                }
                Touch.Drag -> sendPointer(e.x, e.y, BUTTON_LEFT)
                Touch.Multi -> if (e.pointerCount >= 2) {
                    val fx = focusX(e)
                    val fy = focusY(e)
                    val dx = fx - lastFocusX
                    val dy = fy - lastFocusY
                    lastFocusX = fx
                    lastFocusY = fy
                    val (mx, my) = viewport.panBy(dx, dy)
                    if (mx != 0f || my != 0f) invalidate()
                    // 竖直方向平移不动（画面放得下或到边了）→ 当滚轮
                    if (abs(my) < 0.5f && abs(dy) > abs(dx) && !scaleDetector.isInProgress) {
                        wheelAccum += dy
                        while (abs(wheelAccum) >= wheelStep) {
                            val n = if (wheelAccum > 0) 1 else -1
                            wheel(fx, fy, n)
                            wheelAccum -= n * wheelStep
                        }
                    }
                }
                else -> {}
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                when (touch) {
                    Touch.Pending -> click(downX, downY, BUTTON_LEFT)
                    Touch.Drag -> sendPointer(e.x, e.y, 0)
                    else -> {}
                }
                touch = Touch.None
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                if (buttons != 0) sendPointer(e.x, e.y, 0)
                touch = Touch.None
            }
        }
        return true
    }

    private fun focusX(e: MotionEvent, skip: Int = -1): Float {
        var sum = 0f
        var n = 0
        for (i in 0 until e.pointerCount) if (i != skip) { sum += e.getX(i); n++ }
        return if (n == 0) e.x else sum / n
    }

    private fun focusY(e: MotionEvent, skip: Int = -1): Float {
        var sum = 0f
        var n = 0
        for (i in 0 until e.pointerCount) if (i != skip) { sum += e.getY(i); n++ }
        return if (n == 0) e.y else sum / n
    }

    // ---------------- 鼠标 ----------------

    private fun mouseButtons(state: Int): Int {
        var b = 0
        if (state and MotionEvent.BUTTON_PRIMARY != 0) b = b or BUTTON_LEFT
        if (state and MotionEvent.BUTTON_TERTIARY != 0) b = b or BUTTON_MIDDLE
        if (state and MotionEvent.BUTTON_SECONDARY != 0) b = b or BUTTON_RIGHT
        return b
    }

    private fun mouse(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP,
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE, MotionEvent.ACTION_HOVER_MOVE,
            -> {
                if (e.actionMasked == MotionEvent.ACTION_DOWN) requestFocus()
                sendPointer(e.x, e.y, mouseButtons(e.buttonState))
            }
            MotionEvent.ACTION_SCROLL -> {
                val v = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
                val h = e.getAxisValue(MotionEvent.AXIS_HSCROLL)
                if (v != 0f) wheel(e.x, e.y, if (v > 0) maxOf(1, v.toInt()) else minOf(-1, v.toInt()))
                if (h != 0f) wheel(e.x, e.y, if (h > 0) maxOf(1, h.toInt()) else minOf(-1, h.toInt()), horizontal = true)
            }
        }
        return true
    }

    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.isFromSource(InputDevice.SOURCE_MOUSE)) return mouse(e)
        return super.onGenericMotionEvent(e)
    }

    // ---------------- 键盘 ----------------

    /** 发一个键（按下 + 抬起），带上粘滞修饰键。工具条与软键盘都走这里。 */
    fun tapKey(keysym: Int) {
        val d = desktop ?: return
        val hadSticky = sticky.active.isNotEmpty()
        for ((k, down) in sticky.wrap(keysym)) d.key(k, down)
        if (hadSticky) onStickyChanged()
    }

    fun sendText(text: CharSequence) {
        var i = 0
        val s = text.toString()
        while (i < s.length) {
            val cp = s.codePointAt(i)
            tapKey(Keysym.forChar(cp))
            i += Character.charCount(cp)
        }
    }

    /** 组合键（如 Ctrl+Alt+Del）：依次按下，再倒序抬起。 */
    fun chord(vararg keysyms: Int) {
        val d = desktop ?: return
        keysyms.forEach { d.key(it, true) }
        keysyms.reversed().forEach { d.key(it, false) }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = key(keyCode, event, true) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = key(keyCode, event, false) || super.onKeyUp(keyCode, event)

    private fun key(keyCode: Int, event: KeyEvent, down: Boolean): Boolean {
        if (KeyMap.isSystemKey(keyCode)) return false
        val d = desktop ?: return false
        // 修饰键独立转发，所以取字符时去掉 Ctrl/Alt/Meta 的影响（Ctrl+C 发 Control_L + c）
        val meta = event.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK or KeyEvent.META_META_MASK).inv()
        val ks = KeyMap.keysym(keyCode, event.getUnicodeChar(meta)) ?: return false
        if (sticky.active.isNotEmpty() && !KeyMap.isModifierKey(keyCode)) {
            if (down) tapKey(ks)
            return true
        }
        d.key(ks, down)
        return true
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        // 可见密码类型：关掉联想与自动纠错（否则输入法会改写已经发出去的字）；中文输入法仍可组字后上屏
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_NONE
        return object : BaseInputConnection(this, false) {
            private var composing: CharSequence = ""

            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                composing = ""
                sendText(text)
                return true
            }

            override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
                composing = text
                return true
            }

            override fun finishComposingText(): Boolean {
                if (composing.isNotEmpty()) sendText(composing)
                composing = ""
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (composing.isNotEmpty()) {
                    composing = ""
                    return true
                }
                repeat(beforeLength) { tapKey(Keysym.BACKSPACE) }
                repeat(afterLength) { tapKey(Keysym.DELETE) }
                return true
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) onKeyDown(event.keyCode, event)
                else if (event.action == KeyEvent.ACTION_UP) onKeyUp(event.keyCode, event)
                return true
            }
        }
    }

    fun showKeyboard() {
        requestFocus()
        context.getSystemService(InputMethodManager::class.java)?.showSoftInput(this, 0)
    }

    fun hideKeyboard() {
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
    }

    override fun onDetachedFromWindow() {
        desktop?.frame?.onInvalidate = null
        removeCallbacks(longPress)
        super.onDetachedFromWindow()
    }

    companion object {
        const val BUTTON_LEFT = 1
        const val BUTTON_MIDDLE = 2
        const val BUTTON_RIGHT = 4

        /** 调试 / 测量用：最近一次 onDraw 的耗时（ms）。 */
        @Volatile var lastDrawMs = 0f
        internal fun now() = SystemClock.elapsedRealtimeNanos()
    }
}
