package com.ywr.waypoint.feature.remote

import android.view.KeyEvent
import com.ywr.waypoint.core.vnc.Keysym
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewportTest {
    private fun vp(viewW: Float = 1080f, viewH: Float = 2000f, w: Int = 1920, h: Int = 1080) =
        Viewport().apply {
            setView(viewW, viewH)
            setContent(w, h)
        }

    @Test
    fun fitCentersAndLetterboxes() {
        val v = vp()
        assertEquals(1080f / 1920f, v.scale, 1e-4f)
        assertEquals(0f, v.offsetX, 1e-3f)
        // 竖屏放 16:9：上下留黑边、居中
        assertEquals((2000f - 1080f * v.scale) / 2, v.offsetY, 1e-3f)
        assertEquals(960 to 540, v.contentPoint(540f, 1000f))
    }

    @Test
    fun oneToOneAnchorsAndClamps() {
        val v = vp()
        v.setMode(ZoomMode.OneToOne, 100f, 100f)
        assertEquals(1f, v.scale)
        // 锚点在左上角附近：不能把左边空白露出来 → offsetX 钳到 0
        assertEquals(0f, v.offsetX, 1e-3f)
        // 内容 1080 高 < 视图 2000：竖直方向居中
        assertEquals(460f, v.offsetY, 1e-3f)
        v.setMode(ZoomMode.OneToOne, 1900f, 500f)
        assertEquals(1080f - 1920f, v.offsetX, 1e-3f)
    }

    @Test
    fun pinchZoomKeepsFocusPoint() {
        val v = vp()
        val before = v.toContentX(300f) to v.toContentY(1000f)
        v.zoomBy(2f, 300f, 1000f)
        assertEquals(ZoomMode.Free, v.mode)
        assertEquals(2 * 1080f / 1920f, v.scale, 1e-4f)
        assertEquals(before.first, v.toContentX(300f), 0.5f)
        assertEquals(before.second, v.toContentY(1000f), 0.5f)
        // 放大上限 4 倍，缩小下限 = 适应
        v.zoomBy(100f, 0f, 0f)
        assertEquals(4f, v.scale, 1e-4f)
        v.zoomBy(0.0001f, 0f, 0f)
        assertEquals(v.fitScale, v.scale, 1e-4f)
    }

    @Test
    fun panReportsActualMovement() {
        val v = vp()
        // 适应模式下横向放满、竖向居中：哪个方向都动不了 → 平移返回 0（画布会把它当滚轮）
        assertEquals(0f to 0f, v.panBy(50f, 80f))
        v.setMode(ZoomMode.OneToOne)
        val (dx, dy) = v.panBy(100f, 50f)
        assertEquals(100f, dx, 1e-3f)
        assertEquals(0f, dy, 1e-3f)
        // 到左边界后不能再往右拖
        v.panBy(10_000f, 0f)
        assertEquals(0f, v.offsetX, 1e-3f)
    }

    @Test
    fun viewResizeKeepsCenterInFreeMode() {
        val v = vp()
        v.zoomBy(3f, 540f, 1000f)
        val cx = v.toContentX(540f)
        // 软键盘弹出：视图变矮
        v.setView(1080f, 1200f)
        assertEquals(cx, v.toContentX(540f), 1f)
    }

    @Test
    fun contentPointIsClamped() {
        val v = vp()
        assertEquals(0 to 0, v.contentPoint(-100f, -100f))
        assertEquals(1919 to 1079, v.contentPoint(5000f, 5000f))
    }

    @Test
    fun newContentResetsFreeToFit() {
        val v = vp()
        v.zoomBy(2f, 0f, 0f)
        v.setContent(1280, 800)
        assertEquals(ZoomMode.Fit, v.mode)
        assertEquals(1080f / 1280f, v.scale, 1e-4f)
    }
}

class KeyMapTest {
    @Test
    fun specialKeys() {
        assertEquals(Keysym.RETURN, KeyMap.keysym(KeyEvent.KEYCODE_ENTER, '\n'.code))
        assertEquals(Keysym.BACKSPACE, KeyMap.keysym(KeyEvent.KEYCODE_DEL, 0))
        assertEquals(Keysym.DELETE, KeyMap.keysym(KeyEvent.KEYCODE_FORWARD_DEL, 0))
        assertEquals(Keysym.LEFT, KeyMap.keysym(KeyEvent.KEYCODE_DPAD_LEFT, 0))
        assertEquals(Keysym.CONTROL_L, KeyMap.keysym(KeyEvent.KEYCODE_CTRL_LEFT, 0))
        assertEquals(Keysym.SUPER_L, KeyMap.keysym(KeyEvent.KEYCODE_META_LEFT, 0))
        assertEquals(Keysym.f(1), KeyMap.keysym(KeyEvent.KEYCODE_F1, 0))
        assertEquals(Keysym.f(12), KeyMap.keysym(KeyEvent.KEYCODE_F12, 0))
        assertEquals(' '.code, KeyMap.keysym(KeyEvent.KEYCODE_SPACE, ' '.code))
    }

    @Test
    fun characters() {
        assertEquals('a'.code, KeyMap.keysym(KeyEvent.KEYCODE_A, 'a'.code))
        assertEquals('A'.code, KeyMap.keysym(KeyEvent.KEYCODE_A, 'A'.code))
        assertEquals('!'.code, KeyMap.keysym(KeyEvent.KEYCODE_1, '!'.code))
        assertEquals(0x01000000 or 0x4E2D, KeyMap.keysym(KeyEvent.KEYCODE_UNKNOWN, 0x4E2D))
        // 没有字符的键（音量）不转发；死键不转发
        assertEquals(null, KeyMap.keysym(KeyEvent.KEYCODE_VOLUME_UP, 0))
        assertEquals(null, KeyMap.keysym(KeyEvent.KEYCODE_GRAVE, 0x80000000.toInt() or '`'.code))
        assertTrue(KeyMap.isSystemKey(KeyEvent.KEYCODE_BACK))
        assertTrue(KeyMap.isModifierKey(KeyEvent.KEYCODE_SHIFT_RIGHT))
    }

    @Test
    fun stickyModifiersWrapOnce() {
        val s = StickyModifiers()
        s.toggle(Keysym.CONTROL_L)
        s.toggle(Keysym.ALT_L)
        assertEquals(
            listOf(
                Keysym.CONTROL_L to true, Keysym.ALT_L to true, Keysym.DELETE to true, Keysym.DELETE to false,
                Keysym.ALT_L to false, Keysym.CONTROL_L to false,
            ),
            s.wrap(Keysym.DELETE),
        )
        // 用完即清
        assertEquals(listOf('c'.code to true, 'c'.code to false), s.wrap('c'.code))
        // 再点一次 = 取消
        s.toggle(Keysym.SHIFT_L)
        s.toggle(Keysym.SHIFT_L)
        assertTrue(s.active.isEmpty())
    }
}
