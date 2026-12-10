package com.ywr.farport.feature.remote

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import com.ywr.farport.core.session.ImeKeySink
import com.ywr.farport.core.session.KeyIme
import com.ywr.farport.core.session.KeyImeConnection
import com.ywr.farport.core.vnc.Keysym
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 远程桌面画布：一张位图 + 视口变换，自己处理触摸 / 鼠标 / 键盘。
 *
 * 两种指针模式（[pointerMode]，见 docs/ux-remote.md 的手势表）：
 * - **触摸板**（默认）：单指滑动 = 相对移动指针（加速曲线）；轻点 = 在指针处左键；轻点后马上按住拖 = 左键拖动；
 *   长按 = 右键；指针走到画面边上视口自动跟随
 * - **直接触摸**：点哪儿点哪儿；单指拖动 = 左键拖动；长按 = 右键
 *
 * 两种模式共用：双指轻点 = 右键；双指滑动 = 滚轮（松手后带惯性；直接触摸且放大时先平移画面）；双指捏合 = 缩放；
 * 三指滑动 = [onSwipe3]（上：键盘；下：返回；左右：切换显示器）。
 *
 * 外接鼠标按真实按钮 / 悬停 / 滚轮（含中键、横向）转发；外接键盘的每个键（含修饰键、Win/Cmd）原样转发。
 * 软键盘与终端共用 [KeyImeConnection]（:core:session）。
 * 解码线程只调 [RemoteFrame.invalidate]，这里 postInvalidateOnAnimation，主线程只重绘不重组。
 */
@SuppressLint("ViewConstructor")
class RemoteCanvasView(context: Context) : View(context) {
    val viewport = Viewport()
    val sticky = StickyModifiers()

    var pointerMode = PointerMode.Trackpad
        set(v) {
            field = v
            if (v == PointerMode.Trackpad && pointerX < 0 && viewport.contentW > 0) {
                cursor.moveTo(viewport.contentW / 2f, viewport.contentH / 2f)
                pointerX = cursor.ix
                pointerY = cursor.iy
            }
            invalidate()
        }

    /** 缩放模式变了（双指缩放进入自由模式）通知界面更新按钮文字。 */
    var onZoomModeChanged: (ZoomMode) -> Unit = {}

    /** 粘滞修饰键用掉了，通知界面刷新高亮。 */
    var onStickyChanged: () -> Unit = {}

    /** 三指滑动。 */
    var onSwipe3: (SwipeGesture) -> Unit = {}

    /** 用户有任何触摸（悬浮球据此淡出 / 收起）。 */
    var onUserTouch: () -> Unit = {}

    var canvasColor = Color.BLACK

    /** 重绘的帧率上限（30 / 60）。RDP 服务端不限速时，限的是本机上传纹理的频率。 */
    var frameRateCap = 60

    /** 双指滚动倍率（[ScrollSpeed]，0.5×–3×）。 */
    var scrollSpeed = ScrollSpeed.DEFAULT

    /** 预测滚动（跟手，设置 → 远控）：双指滑动先平移本地画面，远端的帧到了以真实帧为准。只对 macOS 生效。 */
    var predictiveScroll = true
        set(v) {
            field = v
            invalidate()
        }

    var desktop: RemoteDesktop? = null
        set(value) {
            field?.frame?.onInvalidate = null
            field = value
            value?.frame?.onInvalidate = { requestFrame() }
            generation = -1
            invalidate()
        }

    private var generation = -1
    private val density = resources.displayMetrics.density
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pointerFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val pointerStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val arrow = Path()

    /** 指针在远端的位置（内容坐标），画本地指针 / 远端指针形状用。 */
    private var pointerX = -1
    private var pointerY = -1
    private var buttons = 0
    private val cursor = TrackpadCursor()

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        val d = density
        arrow.apply {
            moveTo(0f, 0f); lineTo(0f, 17f * d); lineTo(4.5f * d, 12.5f * d); lineTo(8f * d, 19f * d)
            lineTo(10.5f * d, 18f * d); lineTo(7f * d, 11.5f * d); lineTo(12.5f * d, 11.5f * d); close()
        }
    }

    // ---------------- 绘制 ----------------

    @Volatile private var lastDrawAt = 0L
    @Volatile private var drawQueued = false
    private val throttledInvalidate = Runnable {
        drawQueued = false
        postInvalidateOnAnimation()
    }

    /** 解码线程调用：按帧率上限排一次重绘。 */
    private fun requestFrame() {
        val minGap = if (frameRateCap in 1..59) 1000L / frameRateCap else 0L
        val since = SystemClock.uptimeMillis() - lastDrawAt
        if (minGap == 0L || since >= minGap) {
            postInvalidateOnAnimation()
        } else if (!drawQueued) {
            drawQueued = true
            postDelayed(throttledInvalidate, minGap - since)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val hz = display?.refreshRate ?: 60f
        desktop?.frame?.stats?.vsyncNanos = (1e9 / hz.coerceIn(10f, 240f)).toLong()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        viewport.setView(w.toFloat(), h.toFloat())
        if (pointerMode == PointerMode.Trackpad && pointerX >= 0) viewport.ensureVisible(cursor.x, cursor.y, 48f * density)
    }

    override fun onDraw(canvas: Canvas) {
        val t0 = now()
        lastDrawAt = SystemClock.uptimeMillis()
        desktop?.frame?.let { f ->
            val hz = display?.refreshRate
            if (hz != null) f.stats.vsyncNanos = (1e9 / hz.coerceIn(10f, 240f)).toLong()
            f.stats.onDraw()
        }
        draw0(canvas)
        lastDrawMs = (now() - t0) / 1e6f
    }

    private fun draw0(canvas: Canvas) {
        canvas.drawColor(canvasColor)
        val frame = desktop?.frame ?: return
        val snap = frame.snapshot
        val b = snap?.bitmap ?: frame.bitmap ?: return
        if (frame.generation != generation || b.width != viewport.contentW || b.height != viewport.contentH) {
            generation = frame.generation
            predict.reset(snap?.confirmedScroll ?: 0L)
            viewport.setContent(b.width, b.height)
            cursor.setBounds(b.width, b.height)
            if (pointerMode == PointerMode.Trackpad) {
                // 新连接 / 改分辨率：把远端指针挪到我们画的位置，两边一致（不然第一次点击会点在别处）
                if (buttons == 0) sendPointerContent(cursor.ix, cursor.iy, 0) else {
                    pointerX = cursor.ix
                    pointerY = cursor.iy
                }
            }
            onZoomModeChanged(viewport.mode)
        }
        val s = viewport.scale
        bitmapPaint.isFilterBitmap = s != 1f
        val shift = predictedShift(snap, b) * s
        if (shift == 0f) {
            canvas.save()
            canvas.translate(viewport.offsetX, viewport.offsetY)
            canvas.scale(s, s)
            canvas.drawBitmap(b, 0f, 0f, bitmapPaint)
            canvas.restore()
        } else {
            drawShifted(canvas, b, s, shift)
        }
        val cur = frame.cursor
        if (cur != null && pointerX >= 0) {
            canvas.save()
            canvas.translate(viewport.offsetX, viewport.offsetY)
            canvas.scale(s, s)
            canvas.drawBitmap(cur.bitmap, (pointerX - cur.hotX).toFloat(), (pointerY - cur.hotY).toFloat(), bitmapPaint)
            canvas.restore()
        }
        val showLocal = pointerX >= 0 && cur == null && (desktop?.drawsLocalPointer == true || pointerMode == PointerMode.Trackpad)
        if (showLocal) {
            canvas.save()
            canvas.translate(viewport.toScreenX(pointerX.toFloat()), viewport.toScreenY(pointerY.toFloat()))
            canvas.drawPath(arrow, pointerFill)
            canvas.drawPath(arrow, pointerStroke)
            canvas.restore()
        }
    }

    // ---------------- 预测滚动 ----------------

    private val predict = PredictiveScroll()
    private val stripShade = Paint().apply {
        // 空出来的条带（上一帧原样）盖一层 8% 的暗色，从接缝向屏幕外侧渐隐：读起来是「正在更新」而不是「内容重复」
        shader = LinearGradient(0f, 0f, 0f, 1f, 0x14000000, 0x00000000, Shader.TileMode.CLAMP)
    }
    private val stripMatrix = Matrix()
    private val settleCheck = Runnable { invalidate() }

    /** 预测滚动现在开着（设置打开 + 远端支持 + 一格多少像素已知）。顺手把开关同步给协议层。 */
    private fun predicting(): Boolean {
        val d = desktop ?: return false
        val p = d.scrollPrediction ?: return false
        val on = predictiveScroll && d.wheelPixelsPerNotch != null
        if (p.active != on) {
            p.active = on
            predict.reset(d.frame.snapshot?.confirmedScroll ?: 0L)
        }
        return on
    }

    /** 这一帧画面该平移多少（远端像素）；顺带排好下一次检查（淡出动画 / 远端迟迟不认时的认账）。 */
    private fun predictedShift(snap: FrameSnapshot?, b: Bitmap): Float {
        if (snap == null || !predicting()) return 0f
        val now = SystemClock.uptimeMillis()
        val (lo, hi) = PredictiveScroll.limits(viewport.offsetY, b.height, viewport.scale, height.toFloat())
        val d = predict.shift(snap.confirmedScroll, now, lo, hi)
        removeCallbacks(settleCheck)
        if (predict.fading(now)) postInvalidateOnAnimation()
        predict.settleCheckInMs(snap.confirmedScroll, now)?.let { postDelayed(settleCheck, it) }
        return d
    }

    /**
     * 平移 [shift] 屏幕像素画位图：只在远端画面原来占的那块区域里画（不盖到画面外、也不碰悬浮球 / 工具条——它们是另外的视图）；
     * 平移空出来的条带用上一帧原样补上，再盖一层渐隐的暗色。
     */
    private fun drawShifted(canvas: Canvas, b: Bitmap, s: Float, shift: Float) {
        val ox = viewport.offsetX
        val oy = viewport.offsetY
        val left = maxOf(ox, 0f)
        val right = minOf(ox + b.width * s, width.toFloat())
        val top = maxOf(oy, 0f)
        val bottom = minOf(oy + b.height * s, height.toFloat())
        if (right <= left || bottom <= top) return
        val strip = PredictiveScroll.stripPx(oy, b.height, s, height.toFloat(), shift)
        canvas.save()
        canvas.clipRect(left, top, right, bottom)
        if (strip > 0f) {
            val sTop = if (shift > 0f) top else bottom - strip
            canvas.save()
            canvas.clipRect(left, sTop, right, sTop + strip)
            canvas.translate(ox, oy)
            canvas.scale(s, s)
            canvas.drawBitmap(b, 0f, 0f, bitmapPaint)
            canvas.restore()
        }
        canvas.save()
        canvas.translate(ox, oy + shift)
        canvas.scale(s, s)
        canvas.drawBitmap(b, 0f, 0f, bitmapPaint)
        canvas.restore()
        if (strip > 0f) {
            val seam = if (shift > 0f) top + strip else bottom - strip
            val outer = if (shift > 0f) top else bottom
            stripMatrix.setScale(1f, outer - seam)
            stripMatrix.postTranslate(0f, seam)
            stripShade.shader.setLocalMatrix(stripMatrix)
            canvas.drawRect(left, minOf(seam, outer), right, maxOf(seam, outer), stripShade)
        }
        canvas.restore()
    }

    /** 发了 [notches] 格竖向滚轮（正 = 内容向下）：本地画面先跟上。 */
    private fun predictSent(sx: Float, sy: Float, notches: Int) {
        if (notches == 0 || !predicting()) return
        val d = desktop ?: return
        val px = d.wheelPixelsPerNotch ?: return
        val confirmed = d.frame.snapshot?.confirmedScroll ?: return
        predict.onSent((notches * px).toLong(), SystemClock.uptimeMillis(), confirmed)
        val x = if (pointerMode == PointerMode.Trackpad) cursor.ix else viewport.contentPoint(sx, sy).first
        d.scrollPrediction?.armed(x, predict.envLo, predict.envHi)
        invalidate()
    }

    fun setZoomMode(m: ZoomMode) {
        if (pointerX >= 0 && m == ZoomMode.OneToOne) viewport.setMode(m, pointerX.toFloat(), pointerY.toFloat()) else viewport.setMode(m)
        onZoomModeChanged(viewport.mode)
        invalidate()
    }

    /** 多显示器：只看第 [m] 块屏（指针也挪过去）。 */
    fun showMonitor(m: Monitor) {
        viewport.fitRect(m.x, m.y, m.w, m.h)
        cursor.moveTo(m.x + m.w / 2f, m.y + m.h / 2f)
        sendPointerContent(cursor.ix, cursor.iy, buttons)
        onZoomModeChanged(viewport.mode)
        invalidate()
    }

    // ---------------- 指针输出 ----------------

    private fun sendPointerContent(x: Int, y: Int, newButtons: Int) {
        pointerX = x
        pointerY = y
        buttons = newButtons
        desktop?.pointer(x, y, newButtons)
        invalidate()
    }

    /** 直接触摸：屏幕点 → 远端点。 */
    private fun sendPointer(sx: Float, sy: Float, newButtons: Int) {
        val (x, y) = viewport.contentPoint(sx, sy)
        cursor.moveTo(x.toFloat(), y.toFloat())
        sendPointerContent(x, y, newButtons)
    }

    /** 当前指针位置按按钮：触摸板模式在指针处，直接触摸在手指处。 */
    private fun clickAt(sx: Float, sy: Float, button: Int) {
        if (pointerMode == PointerMode.Trackpad) {
            sendPointerContent(cursor.ix, cursor.iy, 0)
            sendPointerContent(cursor.ix, cursor.iy, button)
            sendPointerContent(cursor.ix, cursor.iy, 0)
        } else {
            sendPointer(sx, sy, 0)
            sendPointer(sx, sy, button)
            sendPointer(sx, sy, 0)
        }
    }

    private fun wheelAt(sx: Float, sy: Float, notches: Int, horizontal: Boolean = false) {
        if (notches == 0) return
        val d = desktop ?: return
        if (pointerMode == PointerMode.Trackpad) d.wheel(cursor.ix, cursor.iy, notches, horizontal)
        else {
            val (x, y) = viewport.contentPoint(sx, sy)
            d.wheel(x, y, notches, horizontal)
        }
    }

    /** 双指滑动多少屏幕像素算一格（远端一格多少像素已知时跟视口缩放走，见 [Gestures.wheelStepPx]）。 */
    private fun wheelStep(): Float = Gestures.wheelStepPx(desktop?.wheelPixelsPerNotch, viewport.scale, density, scrollSpeed)

    private val wheelPacer = WheelPacer()
    private var wheelSx = 0f
    private var wheelSy = 0f
    private var wheelFlushPosted = false
    private val wheelFlush = Runnable {
        wheelFlushPosted = false
        flushWheel()
    }

    /** 滑动 / 惯性换算出的格数先攒起来，最多 60 批/秒地发（[WheelPacer]）；[sx]/[sy] 是直接触摸模式下滚轮落点。 */
    private fun queueWheel(sx: Float, sy: Float, vertical: Int, horizontal: Int) {
        if (vertical == 0 && horizontal == 0) return
        wheelSx = sx
        wheelSy = sy
        predictSent(sx, sy, vertical)
        wheelPacer.add(vertical, horizontal)
        flushWheel()
    }

    private fun flushWheel() {
        wheelPacer.take(SystemClock.uptimeMillis())?.let { (v, h) ->
            wheelAt(wheelSx, wheelSy, v)
            wheelAt(wheelSx, wheelSy, h, horizontal = true)
        }
        if (wheelPacer.pending && !wheelFlushPosted) {
            wheelFlushPosted = true
            postDelayed(wheelFlush, wheelPacer.waitMs(SystemClock.uptimeMillis()).coerceAtLeast(1L))
        }
    }

    /** 触摸板：相对移动指针。 */
    private fun moveCursorBy(dx: Float, dy: Float, dtMs: Float) {
        val (cx, cy) = TrackpadMath.delta(dx, dy, dtMs, density, viewport.scale)
        cursor.moveBy(cx, cy)
        if (viewport.scale * viewport.contentW > viewport.viewW + 1 || viewport.scale * viewport.contentH > viewport.viewH + 1) {
            viewport.ensureVisible(cursor.x, cursor.y, 48f * density)
        }
        sendPointerContent(cursor.ix, cursor.iy, buttons)
    }

    // ---------------- 触摸 ----------------

    private enum class Touch { None, Pending, Move, Drag, LongPressed, Multi, Three }

    private var touch = Touch.None
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastT = 0L
    private var lastTapUpAt = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var tapThenHold = false

    private var multiStartAt = 0L
    private var multiMoved = false
    private var zooming = false
    private var startSpan = 0f
    private var multiStartX = 0f
    private var multiStartY = 0f
    private var lastFocusX = 0f
    private var lastFocusY = 0f
    private var threeStartX = 0f
    private var threeStartY = 0f
    private var threeFired = false

    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val wheel = WheelAccumulator()
    private val hWheel = WheelAccumulator()
    private val velocity = VelocityTracker2()
    private val inertia = ScrollInertia()
    private var inertiaLast = 0L
    private var inertiaX = 0f
    private var inertiaY = 0f

    private val inertiaStep = object : Runnable {
        override fun run() {
            if (!inertia.active) return
            val now = SystemClock.uptimeMillis()
            val (dx, dy) = inertia.step((now - inertiaLast).toFloat())
            inertiaLast = now
            val step = wheelStep()
            queueWheel(inertiaX, inertiaY, wheel.add(dy, step), -hWheel.add(dx, step))
            if (inertia.active) postOnAnimation(this)
        }
    }

    private val longPress = Runnable {
        if (touch == Touch.Pending && !tapThenHold) {
            touch = Touch.LongPressed
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            clickAt(downX, downY, BUTTON_RIGHT)
        }
    }

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            if (!zooming || abs(d.scaleFactor - 1f) < 0.001f) return true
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
                onUserTouch()
                inertia.stop()
                downX = e.x
                downY = e.y
                lastX = e.x
                lastY = e.y
                lastT = e.eventTime
                touch = Touch.Pending
                // 触摸板：上一次轻点后很快又按下 = 准备拖动（双击拖）
                tapThenHold = pointerMode == PointerMode.Trackpad && e.eventTime - lastTapUpAt < DOUBLE_TAP_MS &&
                    hypot(e.x - lastTapX, e.y - lastTapY) < slop * 4
                postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(longPress)
                if (touch == Touch.Drag) releaseDrag(e)
                if (e.pointerCount >= 3) {
                    touch = Touch.Three
                    threeStartX = focusX(e)
                    threeStartY = focusY(e)
                    threeFired = false
                } else if (touch != Touch.Three) {
                    touch = Touch.Multi
                    multiStartAt = e.eventTime
                    multiMoved = false
                    zooming = false
                    startSpan = span(e)
                    lastFocusX = focusX(e)
                    lastFocusY = focusY(e)
                    multiStartX = lastFocusX
                    multiStartY = lastFocusY
                    wheel.reset()
                    hWheel.reset()
                    velocity.clear()
                    velocity.add(e.eventTime, lastFocusX, lastFocusY)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> when (touch) {
                Touch.Multi -> {
                    if (e.pointerCount == 2) endMulti(e)
                    // 抬起一根手指后焦点会跳：以剩下的手指重新起算
                    val skip = e.actionIndex
                    lastFocusX = focusX(e, skip)
                    lastFocusY = focusY(e, skip)
                }
                else -> {}
            }
            MotionEvent.ACTION_MOVE -> onMove(e)
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                when (touch) {
                    Touch.Pending -> {
                        if (tapThenHold) {
                            // 双击：第二下也是一次单击（远端自己判定双击）
                            clickAt(downX, downY, BUTTON_LEFT)
                            lastTapUpAt = 0L
                        } else {
                            clickAt(downX, downY, BUTTON_LEFT)
                            lastTapUpAt = e.eventTime
                            lastTapX = e.x
                            lastTapY = e.y
                        }
                    }
                    Touch.Drag -> releaseDrag(e)
                    Touch.Multi -> endMulti(e)
                    else -> {}
                }
                touch = Touch.None
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                if (buttons != 0) {
                    if (pointerMode == PointerMode.Trackpad) sendPointerContent(cursor.ix, cursor.iy, 0) else sendPointer(e.x, e.y, 0)
                }
                touch = Touch.None
            }
        }
        return true
    }

    private fun releaseDrag(e: MotionEvent) {
        if (pointerMode == PointerMode.Trackpad) sendPointerContent(cursor.ix, cursor.iy, 0) else sendPointer(e.x, e.y, 0)
    }

    private fun onMove(e: MotionEvent) {
        val dt = (e.eventTime - lastT).toFloat().coerceAtLeast(1f)
        when (touch) {
            Touch.Pending -> if (hypot(e.x - downX, e.y - downY) > slop) {
                removeCallbacks(longPress)
                if (pointerMode == PointerMode.Trackpad) {
                    touch = if (tapThenHold) Touch.Drag else Touch.Move
                    if (touch == Touch.Drag) sendPointerContent(cursor.ix, cursor.iy, BUTTON_LEFT)
                    moveCursorBy(e.x - lastX, e.y - lastY, dt)
                } else {
                    touch = Touch.Drag
                    sendPointer(downX, downY, 0)
                    sendPointer(downX, downY, BUTTON_LEFT)
                    sendPointer(e.x, e.y, BUTTON_LEFT)
                }
                lastTapUpAt = 0L
            }
            Touch.Move, Touch.Drag -> {
                if (pointerMode == PointerMode.Trackpad) moveCursorBy(e.x - lastX, e.y - lastY, dt)
                else sendPointer(e.x, e.y, BUTTON_LEFT)
            }
            Touch.Multi -> if (e.pointerCount >= 2) multiMove(e)
            Touch.Three -> if (!threeFired) {
                Gestures.swipe(focusX(e) - threeStartX, focusY(e) - threeStartY, 56f * density)?.let {
                    threeFired = true
                    performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    onSwipe3(it)
                }
            }
            else -> {}
        }
        lastX = e.x
        lastY = e.y
        lastT = e.eventTime
    }

    private fun multiMove(e: MotionEvent) {
        val fx = focusX(e)
        val fy = focusY(e)
        val dx = fx - lastFocusX
        val dy = fy - lastFocusY
        lastFocusX = fx
        lastFocusY = fy
        velocity.add(e.eventTime, fx, fy)
        if (!multiMoved && !zooming) {
            // 先判定是捏合还是滑动：两指间距变化大 = 缩放；焦点移动大 = 滚动。判定之前什么都不发
            val spanDelta = abs(span(e) - startSpan)
            val moved = hypot(fx - multiStartX, fy - multiStartY)
            when {
                spanDelta > slop * 1.5f && spanDelta > moved -> zooming = true
                moved > slop -> multiMoved = true
                else -> return
            }
        }
        if (zooming) return
        // 直接触摸且画面放大了：先平移；平移不动（到边 / 画面放得下）的竖直分量当滚轮
        var restY = dy
        var restX = dx
        if (pointerMode == PointerMode.Direct) {
            val (mx, my) = viewport.panBy(dx, dy)
            if (mx != 0f || my != 0f) invalidate()
            restY = if (abs(my) < 0.5f) dy else 0f
            restX = if (abs(mx) < 0.5f) dx else 0f
        }
        val step = wheelStep()
        if (abs(restY) >= abs(restX)) queueWheel(fx, fy, wheel.add(restY, step), 0)
        else queueWheel(fx, fy, 0, -hWheel.add(restX, step))
    }

    private fun endMulti(e: MotionEvent) {
        val dur = e.eventTime - multiStartAt
        if (!multiMoved && !zooming && dur < TWO_FINGER_TAP_MS) {
            // 双指轻点 = 右键
            performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            clickAt(focusX(e), focusY(e), BUTTON_RIGHT)
        } else if (multiMoved && !zooming) {
            val (vx, vy) = velocity.velocity()
            inertiaX = lastFocusX
            inertiaY = lastFocusY
            if (inertia.start(vx, vy)) {
                inertiaLast = SystemClock.uptimeMillis()
                postOnAnimation(inertiaStep)
            }
        }
        touch = Touch.None
        zooming = false
    }

    private fun span(e: MotionEvent): Float =
        if (e.pointerCount < 2) 0f else hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))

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
                if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                    requestFocus()
                    onUserTouch()
                }
                sendPointer(e.x, e.y, mouseButtons(e.buttonState))
            }
            MotionEvent.ACTION_SCROLL -> {
                val (x, y) = viewport.contentPoint(e.x, e.y)
                desktop?.let { d ->
                    val px = d.wheelPixelsPerNotch
                    Gestures.mouseWheelNotches(e.getAxisValue(MotionEvent.AXIS_VSCROLL), px).takeIf { it != 0 }?.let { d.wheel(x, y, it) }
                    Gestures.mouseWheelNotches(e.getAxisValue(MotionEvent.AXIS_HSCROLL), px).takeIf { it != 0 }?.let { d.wheel(x, y, it, true) }
                }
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

    /** 按键映射叠层：按下 / 抬起一组键（按住型）。 */
    fun keysDown(keysyms: List<Int>, down: Boolean) {
        val d = desktop ?: return
        if (down) keysyms.forEach { d.key(it, true) } else keysyms.reversed().forEach { d.key(it, false) }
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

    private val imeSink = object : ImeKeySink {
        override fun commitText(text: CharSequence) = sendText(text)

        override fun sendKey(keyCode: Int) {
            tapKey(if (keyCode == KeyEvent.KEYCODE_FORWARD_DEL) Keysym.DELETE else Keysym.BACKSPACE)
        }

        override fun onKeyEvent(event: KeyEvent): Boolean = when (event.action) {
            KeyEvent.ACTION_DOWN -> key(event.keyCode, event, true)
            KeyEvent.ACTION_UP -> key(event.keyCode, event, false)
            else -> false
        }

        override fun onEditorAction() = tapKey(Keysym.RETURN)
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        KeyIme.configure(outAttrs)
        return KeyImeConnection(this, imeSink)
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
        removeCallbacks(throttledInvalidate)
        removeCallbacks(wheelFlush)
        removeCallbacks(settleCheck)
        wheelFlushPosted = false
        wheelPacer.clear()
        inertia.stop()
        super.onDetachedFromWindow()
    }

    companion object {
        const val BUTTON_LEFT = 1
        const val BUTTON_MIDDLE = 2
        const val BUTTON_RIGHT = 4
        const val DOUBLE_TAP_MS = 300L
        const val TWO_FINGER_TAP_MS = 250L

        /** 调试 / 测量用：最近一次 onDraw 的耗时（ms）。 */
        @Volatile var lastDrawMs = 0f
        internal fun now() = SystemClock.elapsedRealtimeNanos()
    }
}
