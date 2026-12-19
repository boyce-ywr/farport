use super::{Desktops, Entry, Failure};
use farport_rdp_core::{InputEvent, SessionState};
use std::cell::RefCell;
use std::collections::HashSet;
use std::ptr::null_mut;
use std::sync::{mpsc, Arc, Weak};
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::System::Threading::GetCurrentThreadId;
use windows_sys::Win32::UI::Input::KeyboardAndMouse::{GetAsyncKeyState, VK_CONTROL, VK_ESCAPE, VK_F4, VK_LWIN, VK_RWIN, VK_SHIFT, VK_TAB};
use windows_sys::Win32::UI::WindowsAndMessaging::{CallNextHookEx, GetForegroundWindow, GetMessageW, PeekMessageW, PostThreadMessageW, SetWindowsHookExW, UnhookWindowsHookEx, KBDLLHOOKSTRUCT, LLKHF_ALTDOWN, LLKHF_EXTENDED, LLKHF_UP, MSG, PM_NOREMOVE, WH_KEYBOARD_LL, WM_QUIT};

struct Shortcuts {
    window: usize,
    entry: Weak<Entry>,
    capture: bool,
    pressed: HashSet<u16>,
}

thread_local! { static SHORTCUTS: RefCell<Option<Shortcuts>> = const { RefCell::new(None) }; }

pub(super) struct Hook {
    thread: u32,
    entry: Weak<Entry>,
}

impl Drop for Hook {
    fn drop(&mut self) {
        unsafe { PostThreadMessageW(self.thread, WM_QUIT, 0, 0); }
        if let Some(entry) = self.entry.upgrade() { entry.session.input(InputEvent::ReleaseAll); }
    }
}

fn remote(key: u16, alt: bool, control: bool, shift: bool, capture: bool) -> bool {
    match key {
        VK_LWIN | VK_RWIN => capture,
        VK_TAB => capture && alt && !control,
        VK_ESCAPE => control && shift && !alt || capture && alt && !control,
        VK_F4 => alt,
        _ => false,
    }
}

unsafe extern "system" fn shortcut(code: i32, message: usize, data: isize) -> isize {
    let handled = code == 0 && SHORTCUTS.with(|slot| {
        let Ok(mut slot) = slot.try_borrow_mut() else { return false };
        let Some(target) = slot.as_mut() else { return false };
        if GetForegroundWindow() as usize != target.window { return false; }
        let event = &*(data as *const KBDLLHOOKSTRUCT);
        let key = event.vkCode as u16;
        if !matches!(key, VK_LWIN | VK_RWIN | VK_TAB | VK_ESCAPE | VK_F4) { return false; }
        let pressed = event.flags & LLKHF_UP == 0;
        if pressed {
            let held = |modifier: u16| GetAsyncKeyState(i32::from(modifier)) < 0;
            if !remote(key, event.flags & LLKHF_ALTDOWN != 0, held(VK_CONTROL), held(VK_SHIFT), target.capture) { return false; }
        } else if !target.pressed.remove(&key) { return false; }
        let Some(entry) = target.entry.upgrade() else { return false };
        let Ok(current) = entry.shortcuts.try_lock() else { return false };
        if current.as_ref().is_none_or(|hook| hook.thread != GetCurrentThreadId()) { return false; }
        if !matches!(entry.session.state(), SessionState::Connected { .. }) { return false; }
        let sent = entry.session.input(InputEvent::Key { code: event.scanCode as u8, extended: event.flags & LLKHF_EXTENDED != 0, pressed });
        if sent && pressed { target.pressed.insert(key); }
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
        if !focused { return Ok(()); }
        let mut current = entry.shortcuts.lock().unwrap();
        current.take();
        let weak = Arc::downgrade(&entry);
        let (tx, rx) = mpsc::sync_channel(1);
        std::thread::Builder::new().name("farport-rdp-shortcuts".into()).spawn(move || unsafe {
            let mut message = MSG::default();
            PeekMessageW(&mut message, null_mut(), 0, 0, PM_NOREMOVE);
            let hook = SetWindowsHookExW(WH_KEYBOARD_LL, Some(shortcut), GetModuleHandleW(std::ptr::null()), 0);
            if hook.is_null() { return; }
            SHORTCUTS.set(Some(Shortcuts { window: hwnd, entry: weak, capture, pressed: HashSet::new() }));
            if tx.send(GetCurrentThreadId()).is_ok() {
                while GetMessageW(&mut message, null_mut(), 0, 0) > 0 {}
            }
            UnhookWindowsHookEx(hook);
        }).map_err(|error| error.to_string())?;
        if let Ok(thread) = rx.recv() {
            *current = Some(Hook { thread, entry: Arc::downgrade(&entry) });
        } else {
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
            assert!(!remote(VK_ESCAPE, true, true, false, capture));
            assert!(remote(VK_ESCAPE, false, true, true, capture));
            assert!(remote(VK_F4, true, false, false, capture));
        }
    }
}
