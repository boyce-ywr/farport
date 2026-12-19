use crate::channels::{checked, supported};
use ironrdp::client::rdp::{RdpClient, RdpInputSender};
use ironrdp_cliprdr::backend::{ClipboardMessage as Message, ClipboardMessageProxy, CliprdrBackend, CliprdrBackendFactory};
use ironrdp_cliprdr::pdu::{ClipboardFormat, ClipboardFormatId as Id, ClipboardGeneralCapabilityFlags, FileContentsRequest, FileContentsResponse, FileDescriptor, FormatDataRequest, FormatDataResponse, LockDataId};
use ironrdp_cliprdr_native::WinClipboard;
use std::collections::VecDeque;
use std::sync::{Arc, Mutex, Weak, mpsc};
use windows_sys::Win32::System::Com::{CoInitializeEx, CoUninitialize, COINIT_APARTMENTTHREADED};
use windows_sys::Win32::System::DataExchange::GetClipboardSequenceNumber;
use windows_sys::Win32::System::Threading::GetCurrentThreadId;
use windows_sys::Win32::UI::WindowsAndMessaging::{DispatchMessageW, GetMessageW, MSG, PostThreadMessageW, WM_QUIT};

type Native = Mutex<Box<dyn CliprdrBackend>>;
type Decision = Box<dyn FnOnce(&mut State) + Send>;
type Prompt = Arc<dyn Fn(u32, bool) + Send + Sync>;

#[derive(Default)]
struct State {
    active: bool,
    generation: u32,
    pending: Option<(u32, Decision)>,
    native: Option<Weak<Native>>,
    ready: bool,
    inbound: bool,
    offered: Option<(u32, Vec<Id>)>,
    files: Option<u32>,
    approved: Option<u32>,
    replies: Replies,
}

#[derive(Default)]
struct Replies(VecDeque<Option<bool>>);

impl Replies {
    fn submitted(&mut self, sent: bool) {
        self.0.push_back(if sent { None } else { Some(false) });
    }

    fn complete(&mut self, response: Option<bool>) -> Vec<bool> {
        if let Some(ok) = response && let Some(front) = self.0.front_mut() { *front = Some(ok); }
        let mut ready = Vec::new();
        while let Some(Some(ok)) = self.0.front().copied() {
            self.0.pop_front();
            ready.push(ok);
        }
        ready
    }
}

impl State {
    fn flush(&mut self, response: Option<bool>) {
        let replies = self.replies.complete(response);
        if let Some(native) = self.native.as_ref().and_then(Weak::upgrade) {
            for reply in replies { native.lock().unwrap().on_format_list_response(reply); }
        }
    }
}

#[derive(Clone)]
pub struct Clipboard {
    state: Arc<Mutex<State>>,
    prompt: Option<Prompt>,
}

impl std::fmt::Debug for Clipboard {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.debug_struct("Clipboard").field("ask", &self.prompt.is_some()).finish()
    }
}

fn sequence() -> u32 { unsafe { GetClipboardSequenceNumber() } }

impl Clipboard {
    pub fn new(prompt: Option<Prompt>) -> Self {
        Self { state: Default::default(), prompt }
    }

    pub fn activate(&self, active: bool) {
        let mut state = self.state.lock().unwrap();
        if state.active == active { return; }
        state.active = active;
        state.pending = None;
        if !active {
            state.offered = None;
            state.files = None;
            state.approved = None;
        } else if state.ready {
            let native = state.native.as_ref().and_then(Weak::upgrade);
            drop(state);
            if let Some(native) = native { native.lock().unwrap().on_request_format_list(); }
        }
    }

    pub fn answer(&self, token: u32, allow: bool) {
        let mut state = self.state.lock().unwrap();
        if token != state.generation || !state.active { return; }
        if let Some((snapshot, accept)) = state.pending.take() && allow && sequence() == snapshot { accept(&mut state); }
    }

    fn offer(&self, inbound: bool, empty: bool, accept: impl FnOnce(&mut State) + Send + 'static) {
        let mut state = self.state.lock().unwrap();
        let snapshot = sequence();
        let enabled = state.ready && state.active && !empty;
        let ask = self.prompt.is_some() && (inbound || state.approved != Some(snapshot));
        if !inbound {
            state.replies.submitted(enabled && !ask);
            state.flush(None);
        }
        state.generation = state.generation.wrapping_add(1);
        let token = state.generation;
        state.pending = None;
        state.offered = None;
        state.files = None;
        if !enabled { return; }
        state.inbound = false;
        if let Some(prompt) = &self.prompt && ask {
            let decision: Decision = if inbound { Box::new(accept) } else { Box::new(move |state| {
                state.approved = Some(snapshot);
                if let Some(native) = state.native.as_ref().and_then(Weak::upgrade) { native.lock().unwrap().on_request_format_list(); }
            }) };
            state.pending = Some((snapshot, decision));
            drop(state);
            prompt(token, inbound);
        } else {
            accept(&mut state);
        }
    }
}

#[derive(Clone, Debug)]
struct Proxy {
    sender: RdpInputSender,
    clipboard: Clipboard,
    reads: Arc<Mutex<VecDeque<Id>>>,
    writes: Arc<Mutex<VecDeque<(Id, u32)>>>,
}

impl Proxy {
    fn send(&self, message: Message) { let _ = self.sender.send_clipboard(message); }
}

impl ClipboardMessageProxy for Proxy {
    fn send_clipboard_message(&self, message: Message) {
        match message {
            Message::SendInitiateCopy(mut formats) => {
                formats.retain(|format| supported(format) && !format.id().is_registered());
                let sender = self.sender.clone();
                self.clipboard.offer(false, formats.is_empty(), move |state| {
                    state.offered = Some((sequence(), formats.iter().map(ClipboardFormat::id).collect()));
                    let _ = sender.send_clipboard(Message::SendInitiateCopy(formats));
                });
            }
            Message::SendInitiateFileCopy(files) => {
                let sender = self.sender.clone();
                self.clipboard.offer(false, files.is_empty(), move |state| {
                    state.files = Some(sequence());
                    let _ = sender.send_clipboard(Message::SendInitiateFileCopy(files));
                });
            }
            Message::SendFormatData(response) => {
                let response = match self.writes.lock().unwrap().pop_front() {
                    Some((id, snapshot)) if sequence() == snapshot => checked(id, response),
                    _ => FormatDataResponse::new_error(),
                };
                self.send(Message::SendFormatData(response));
            }
            Message::SendInitiatePaste(id) => {
                let state = self.clipboard.state.lock().unwrap();
                if !state.inbound {
                    let native = state.native.as_ref().and_then(Weak::upgrade);
                    drop(state);
                    if let Some(native) = native { native.lock().unwrap().on_format_data_response(FormatDataResponse::new_error()); }
                    return;
                }
                self.reads.lock().unwrap().push_back(id);
                self.send(message);
            }
            other => self.send(other),
        }
    }
}

struct Factory {
    native: Box<dyn CliprdrBackendFactory + Send>,
    proxy: Proxy,
}

impl CliprdrBackendFactory for Factory {
    fn build_cliprdr_backend(&self) -> Box<dyn CliprdrBackend> {
        let native = Arc::new(Mutex::new(self.native.build_cliprdr_backend()));
        let mut state = self.proxy.clipboard.state.lock().unwrap();
        state.native = Some(Arc::downgrade(&native));
        state.ready = false;
        state.inbound = false;
        state.approved = None;
        state.replies = Replies::default();
        state.pending = None;
        state.offered = None;
        state.files = None;
        self.proxy.reads.lock().unwrap().clear();
        self.proxy.writes.lock().unwrap().clear();
        Box::new(Backend { native, proxy: self.proxy.clone() })
    }
}

#[derive(Debug)]
struct Backend {
    native: Arc<Native>,
    proxy: Proxy,
}

ironrdp::core::impl_as_any!(Backend);

impl CliprdrBackend for Backend {
    fn temporary_directory(&self) -> &str { ".cliprdr" }
    fn client_capabilities(&self) -> ClipboardGeneralCapabilityFlags { self.native.lock().unwrap().client_capabilities() }
    fn on_ready(&mut self) {
        let active = {
            let mut state = self.proxy.clipboard.state.lock().unwrap();
            state.ready = true;
            state.active
        };
        let mut native = self.native.lock().unwrap();
        native.on_ready();
        if active { native.on_request_format_list(); }
    }
    fn on_request_format_list(&mut self) { self.proxy.send(Message::SendInitiateCopy(Vec::new())); }
    fn on_format_list_response(&mut self, ok: bool) { self.proxy.clipboard.state.lock().unwrap().flush(Some(ok)); }
    fn on_process_negotiated_capabilities(&mut self, flags: ClipboardGeneralCapabilityFlags) { self.native.lock().unwrap().on_process_negotiated_capabilities(flags); }
    fn on_remote_copy(&mut self, formats: &[ClipboardFormat]) {
        let formats: Vec<_> = formats.iter().filter(|format| supported(format)).cloned().collect();
        {
            let mut state = self.proxy.clipboard.state.lock().unwrap();
            state.pending = None;
            state.inbound = false;
        }
        if formats.is_empty() { return; }
        let native = Arc::downgrade(&self.native);
        self.proxy.clipboard.offer(true, false, move |state| {
            state.inbound = true;
            if let Some(native) = native.upgrade() { native.lock().unwrap().on_remote_copy(&formats); }
        });
    }
    fn on_format_data_request(&mut self, request: FormatDataRequest) {
        let snapshot = sequence();
        let allowed = self.proxy.clipboard.state.lock().unwrap().offered.as_ref().is_some_and(|(number, formats)| *number == snapshot && formats.contains(&request.format));
        if !allowed {
            self.proxy.send(Message::SendFormatData(FormatDataResponse::new_error()));
            return;
        }
        self.proxy.writes.lock().unwrap().push_back((request.format, snapshot));
        self.native.lock().unwrap().on_format_data_request(request);
    }
    fn on_format_data_response(&mut self, response: FormatDataResponse<'_>) {
        let id = self.proxy.reads.lock().unwrap().pop_front();
        let response = id.map_or_else(FormatDataResponse::new_error, |id| checked(id, response));
        self.native.lock().unwrap().on_format_data_response(response);
    }
    fn on_file_contents_request(&mut self, request: FileContentsRequest) {
        if self.proxy.clipboard.state.lock().unwrap().files == Some(sequence()) {
            self.native.lock().unwrap().on_file_contents_request(request);
        } else {
            self.proxy.send(Message::SendFileContentsResponse(FileContentsResponse::new_error(request.stream_id)));
        }
    }
    fn on_file_contents_response(&mut self, response: FileContentsResponse<'_>) { self.native.lock().unwrap().on_file_contents_response(response); }
    fn on_lock(&mut self, id: LockDataId) { self.native.lock().unwrap().on_lock(id); }
    fn on_unlock(&mut self, id: LockDataId) { self.native.lock().unwrap().on_unlock(id); }
    fn on_remote_file_list(&mut self, files: &[FileDescriptor], id: Option<u32>) {
        self.proxy.reads.lock().unwrap().pop_front();
        self.native.lock().unwrap().on_remote_file_list(files, id);
    }
    fn on_outgoing_locks_cleared(&mut self, ids: &[LockDataId]) { self.native.lock().unwrap().on_outgoing_locks_cleared(ids); }
    fn now_ms(&self) -> u64 { self.native.lock().unwrap().now_ms() }
    fn elapsed_ms(&self, since: u64) -> u64 { self.native.lock().unwrap().elapsed_ms(since) }
}

pub(crate) struct Pump(u32);

struct Apartment;

impl Drop for Apartment {
    fn drop(&mut self) { unsafe { CoUninitialize(); } }
}

impl Drop for Pump {
    fn drop(&mut self) { unsafe { PostThreadMessageW(self.0, WM_QUIT, 0, 0); } }
}

pub(crate) fn attach(client: RdpClient, clipboard: Option<Clipboard>) -> Result<(RdpClient, Option<Pump>), String> {
    let Some(clipboard) = clipboard else { return Ok((client, None)); };
    let proxy = Proxy { sender: client.input_sender(), clipboard, reads: Default::default(), writes: Default::default() };
    let (tx, rx) = mpsc::sync_channel(1);
    std::thread::Builder::new().name("farport-cliprdr".into()).spawn(move || {
        if unsafe { CoInitializeEx(std::ptr::null(), COINIT_APARTMENTTHREADED as u32) } < 0 { return; }
        let _apartment = Apartment;
        let Ok(native) = WinClipboard::with_file_transfer(proxy.clone(), true) else { return; };
        let factory = Factory { native: native.backend_factory(), proxy };
        if tx.send((factory, unsafe { GetCurrentThreadId() })).is_err() { return; }
        let mut msg = MSG::default();
        unsafe {
            while GetMessageW(&mut msg, std::ptr::null_mut(), 0, 0) > 0 { DispatchMessageW(&msg); }
        }
    }).map_err(|error| error.to_string())?;
    let (factory, thread) = rx.recv().map_err(|_| "Windows clipboard initialization failed".to_owned())?;
    Ok((client.with_cliprdr_backend_factory(Box::new(factory)), Some(Pump(thread))))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn approval_only_applies_to_one_current_offer() {
        let (tx, rx) = mpsc::channel();
        let clipboard = Clipboard::new(Some(Arc::new(move |token, inbound| tx.send((token, inbound)).unwrap())));
        clipboard.state.lock().unwrap().ready = true;
        clipboard.activate(true);
        clipboard.offer(true, false, |_| panic!("stale"));
        let (old, _) = rx.recv().unwrap();
        clipboard.offer(true, false, |state| state.inbound = true);
        let (current, inbound) = rx.recv().unwrap();
        assert!(inbound);
        clipboard.answer(old, true);
        assert!(!clipboard.state.lock().unwrap().inbound);
        clipboard.answer(current, true);
        assert!(clipboard.state.lock().unwrap().inbound);
        clipboard.offer(true, false, |_| panic!("denied"));
        let (denied, _) = rx.recv().unwrap();
        clipboard.answer(denied, false);
        clipboard.answer(denied, true);
        clipboard.offer(true, false, |_| panic!("inactive"));
        let (inactive, _) = rx.recv().unwrap();
        clipboard.activate(false);
        clipboard.answer(inactive, true);
        assert!(clipboard.state.lock().unwrap().pending.is_none());
    }

    #[test]
    fn skipped_native_offers_do_not_shift_file_acknowledgements() {
        let mut replies = Replies::default();
        replies.submitted(true);
        replies.submitted(false);
        replies.submitted(true);
        assert!(replies.complete(None).is_empty());
        assert_eq!(replies.complete(Some(true)), [true, false]);
        assert_eq!(replies.complete(Some(true)), [true]);
    }
}
