//! 桌面有焦点时的系统快捷键：低级键盘钩子。
//!
//! Win、Alt+Tab、Ctrl+Shift+Esc 这类组合在到达 WebView 之前就被系统处理掉了，界面里的按键事件拿不到。
//! 桌面有焦点时装一个 `WH_KEYBOARD_LL` 钩子，把它们按扫描码转给远端、不交给本机：
//!
//! | 按键 | 什么时候转发 |
//! | --- | --- |
//! | Ctrl+Shift+Esc、Alt+F4 | 桌面有焦点就转发（否则本机会开任务管理器、关掉 Farport） |
//! | Win、Win 加其他键、Alt+Tab、Alt+Esc、Ctrl+Esc | 打开“捕获系统快捷键”后才转发 |
//! | Ctrl+Alt+Del | 永远到不了这里（安全注意序列），用工具栏或 Ctrl+Alt+End |
//!
//! 只读时一个都不转发。钩子线程只在桌面有焦点时存在，失焦即卸载并让远端松开所有键。
//! 每次回调都计数（[`Counters`]），“复制连接诊断”里能看到钩子到底有没有被系统调用、转发了几个键。
//!
//! 已知限制（2026-12-20 在 Windows Server 2025 上实测，见 `docs/issues/2026-12-20-Windows内嵌RDP系统快捷键与实机补测.md`）：
//! Farport 的窗口在前台时，这个钩子装上了却收不到回调，Win、Alt+Tab 仍由本机处理；同一会话里别的窗口在前台时，
//! 同样的钩子收得到。在远程桌面会话里和挪到控制台之后结果相同，不是嵌套远程桌面造成的。换到主线程、给钩子线程建窗口
//! 都没有改善。这时界面会提示改用工具栏的“发送按键”。
use super::{Desktops, Entry, Failure};
use farport_rdp_core::{InputEvent, SessionState};
use std::cell::RefCell;
use std::collections::HashSet;
use std::ptr::null_mut;
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::{mpsc, Arc, Weak};
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::System::Threading::GetCurrentThreadId;
use windows_sys::Win32::UI::Input::KeyboardAndMouse::{GetAsyncKeyState, VK_CONTROL, VK_ESCAPE, VK_F4, VK_LWIN, VK_RWIN, VK_SHIFT, VK_TAB};
use windows_sys::Win32::UI::WindowsAndMessaging::{CallNextHookEx, GetForegroundWindow, GetMessageW, PeekMessageW, PostThreadMessageW, SetWindowsHookExW, UnhookWindowsHookEx, KBDLLHOOKSTRUCT, LLKHF_ALTDOWN, LLKHF_EXTENDED, LLKHF_INJECTED, LLKHF_UP, MSG, PM_NOREMOVE, WH_KEYBOARD_LL, WM_QUIT};

/// 钩子的计数。全部是累计值，会话关闭时一起丢掉。
#[derive(Default)]
pub(super) struct Counters {
    /// 钩子装上了几次（每次获得焦点装一次）。
    installs: AtomicU32,
    /// `SetWindowsHookExW` 失败的次数。
    failures: AtomicU32,
    /// 系统调用钩子的次数（任何键，不管前台是谁）。为 0 说明系统根本没把键盘事件交给钩子。
    callbacks: AtomicU32,
    /// 其中前台是这个桌面窗口、且是 Win、Tab、Esc、F4 的。
    candidates: AtomicU32,
    /// 其中带“注入”标志的（SendInput 等程序合成的按键）。
    injected: AtomicU32,
    /// 转给远端、没交给本机的。
    forwarded: AtomicU32,
    /// 最近一个候选键的虚拟键码。
    last_key: AtomicU32,
}

impl Counters {
    pub(super) fn json(&self, installed: bool, view_only: bool) -> serde_json::Value {
        let get = |value: &AtomicU32| value.load(Ordering::Relaxed);
        serde_json::json!({
            "installed": installed, "viewOnly": view_only, "installs": get(&self.installs), "failures": get(&self.failures), "callbacks": get(&self.callbacks),
            "candidates": get(&self.candidates), "injected": get(&self.injected), "forwarded": get(&self.forwarded), "lastKey": get(&self.last_key),
        })
    }
}

struct Shortcuts {
    window: usize,
    entry: Weak<Entry>,
    capture: bool,
    pressed: HashSet<u16>,
}

thread_local! { static SHORTCUTS: RefCell<Option<Shortcuts>> = const { RefCell::new(None) }; }

pub(super) struct Hook {
    thread: u32,
    window: usize,
    capture: bool,
    entry: Weak<Entry>,
}

impl Drop for Hook {
    fn drop(&mut self) {
        unsafe { PostThreadMessageW(self.thread, WM_QUIT, 0, 0); }
        if let Some(entry) = self.entry.upgrade() { entry.session.input(InputEvent::ReleaseAll); }
    }
}

/// 这个键（按下时）要不要转给远端。
fn remote(key: u16, alt: bool, control: bool, shift: bool, capture: bool) -> bool {
    match key {
        VK_LWIN | VK_RWIN => capture,
        VK_TAB => capture && alt && !control,
        // Ctrl+Shift+Esc 总是转发；Alt+Esc、Ctrl+Esc（开始菜单）要捕获时才转发。
        VK_ESCAPE => control && shift && !alt || capture && alt && !control || capture && control && !alt && !shift,
        VK_F4 => alt,
        _ => false,
    }
}

unsafe extern "system" fn shortcut(code: i32, message: usize, data: isize) -> isize {
    let handled = code == 0 && SHORTCUTS.with(|slot| {
        let Ok(mut slot) = slot.try_borrow_mut() else { return false };
        let Some(target) = slot.as_mut() else { return false };
        let Some(entry) = target.entry.upgrade() else { return false };
        entry.keys.callbacks.fetch_add(1, Ordering::Relaxed);
        let event = &*(data as *const KBDLLHOOKSTRUCT);
        let key = event.vkCode as u16;
        if !matches!(key, VK_LWIN | VK_RWIN | VK_TAB | VK_ESCAPE | VK_F4) { return false; }
        if GetForegroundWindow() as usize != target.window { return false; }
        entry.keys.candidates.fetch_add(1, Ordering::Relaxed);
        entry.keys.last_key.store(u32::from(key), Ordering::Relaxed);
        if event.flags & LLKHF_INJECTED != 0 { entry.keys.injected.fetch_add(1, Ordering::Relaxed); }
        let pressed = event.flags & LLKHF_UP == 0;
        if pressed {
            if entry.session.view_only() { return false; }
            let held = |modifier: u16| GetAsyncKeyState(i32::from(modifier)) < 0;
            if !remote(key, event.flags & LLKHF_ALTDOWN != 0, held(VK_CONTROL), held(VK_SHIFT), target.capture) { return false; }
        } else if !target.pressed.remove(&key) { return false; }
        let Ok(current) = entry.shortcuts.try_lock() else { return false };
        if current.as_ref().is_none_or(|hook| hook.thread != GetCurrentThreadId()) { return false; }
        if !matches!(entry.session.state(), SessionState::Connected { .. }) { return false; }
        let sent = entry.session.input(InputEvent::Key { code: event.scanCode as u8, extended: event.flags & LLKHF_EXTENDED != 0, pressed });
        if sent && pressed { target.pressed.insert(key); }
        if sent { entry.keys.forwarded.fetch_add(1, Ordering::Relaxed); }
        sent
    });
    if handled { 1 } else { CallNextHookEx(null_mut(), code, message, data) }
}

impl Desktops {
    pub fn keyboard(&self, window: &tauri::Window, id: u32, focused: bool, capture: bool) -> Result<(), Failure> {
        let entry = self.entry(id)?;
        if entry.place.lock().unwrap().0 != window.label() { return Ok(()); }
        let hwnd = window.hwnd().map_err(|error| error.to_string())?.0 as usize;
        let focused = focused && unsafe { GetForegroundWindow() as usize == hwnd };
        self.focus(id, focused)?;
        let mut current = entry.shortcuts.lock().unwrap();
        if !focused || entry.session.view_only() { current.take(); return Ok(()); }
        // 界面在焦点、状态变化时会反复报告“有焦点”：钩子已经按同样的设置装着就不重装。
        if current.as_ref().is_some_and(|hook| hook.window == hwnd && hook.capture == capture) { return Ok(()); }
        current.take();
        let weak = Arc::downgrade(&entry);
        let (tx, rx) = mpsc::sync_channel(1);
        std::thread::Builder::new().name("farport-rdp-shortcuts".into()).spawn(move || unsafe {
            let mut message = MSG::default();
            // 先建好消息队列：钩子回调要靠这个线程取消息才会被调用。
            PeekMessageW(&mut message, null_mut(), 0, 0, PM_NOREMOVE);
            let hook = SetWindowsHookExW(WH_KEYBOARD_LL, Some(shortcut), GetModuleHandleW(std::ptr::null()), 0);
            if hook.is_null() { return; }
            SHORTCUTS.set(Some(Shortcuts { window: hwnd, entry: weak, capture, pressed: HashSet::new() }));
            if tx.send(GetCurrentThreadId()).is_ok() {
                while GetMessageW(&mut message, null_mut(), 0, 0) > 0 {}
            }
            UnhookWindowsHookEx(hook);
            SHORTCUTS.set(None);
        }).map_err(|error| error.to_string())?;
        if let Ok(thread) = rx.recv() {
            entry.keys.installs.fetch_add(1, Ordering::Relaxed);
            *current = Some(Hook { thread, window: hwnd, capture, entry: Arc::downgrade(&entry) });
        } else {
            entry.keys.failures.fetch_add(1, Ordering::Relaxed);
            super::send_json(&entry.output, serde_json::json!({"type":"shortcutUnavailable"}));
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn system_keys_require_capture_but_farport_prefix_stays_local() {
        for capture in [false, true] {
            assert_eq!(remote(VK_LWIN, false, false, false, capture), capture);
            assert_eq!(remote(VK_TAB, true, false, false, capture), capture);
            assert!(!remote(VK_ESCAPE, true, true, false, capture), "Ctrl+Alt+Esc 是释放键盘，留在本机");
            assert!(remote(VK_ESCAPE, false, true, true, capture), "Ctrl+Shift+Esc 总是发给远端");
            assert_eq!(remote(VK_ESCAPE, false, true, false, capture), capture, "Ctrl+Esc 跟 Win 一样");
            assert!(!remote(VK_ESCAPE, false, false, false, capture), "单独的 Esc 走普通按键路径");
            assert!(remote(VK_F4, true, false, false, capture));
            assert!(!remote(VK_TAB, false, false, false, capture), "单独的 Tab 走普通按键路径");
        }
    }
}
