use std::time::Duration;

#[cfg(any(windows, test))]
use ironrdp_cliprdr::pdu::{ClipboardFormat, ClipboardFormatId as Id, ClipboardFormatName, FormatDataResponse};
#[cfg(windows)]
pub use crate::win_clipboard::Clipboard;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum Audio {
    Local,
    Remote,
    #[default]
    Off,
}

#[derive(Clone, Debug, Default)]
pub struct Channels {
    pub audio: Audio,
    pub latency_ms: Option<u16>,
    #[cfg(windows)]
    pub clipboard: Option<Clipboard>,
}

impl Channels {
    /// 本机播放的缓冲。默认 60 ms：Windows Server 2025 回环实测，声音块约 20 ms 一块、间隔最大约 40 ms，
    /// 加 ±15 ms 网络抖动也不断音；100 ms 时音画差多出约 40 ms。网络更差时由用户调高。
    pub fn latency(&self) -> Duration {
        Duration::from_millis(self.latency_ms.unwrap_or(60).clamp(40, 300).into())
    }
}

#[cfg(any(windows, test))]
pub(crate) fn supported(format: &ClipboardFormat) -> bool {
    matches!(format.id(), Id::CF_UNICODETEXT | Id::CF_DIB | Id::CF_DIBV5)
        || (format.id().is_registered() && format.name() == Some(&ClipboardFormatName::FILE_LIST))
}

/// 远端发来的格式列表里，`CF_DIB` 排在 `CF_DIBV5` 前面时，后者是远端系统从前者合成的：
/// Windows 从带 `BI_BITFIELDS` 掩码的 `CF_DIB` 合成 `CF_DIBV5` 时会把掩码当像素，整幅图错开 3 个像素。
/// 这时只要 `CF_DIB`，本机需要 `CF_DIBV5` 时由本机系统从它转换。本机发往远端的方向，原生后端已经这样做了。
#[cfg(any(windows, test))]
pub(crate) fn inbound_formats(formats: &[ClipboardFormat]) -> Vec<ClipboardFormat> {
    let mut kept: Vec<ClipboardFormat> = formats.iter().filter(|format| supported(format)).cloned().collect();
    let first_bitmap = kept.iter().find(|format| matches!(format.id(), Id::CF_DIB | Id::CF_DIBV5)).map(ClipboardFormat::id);
    if first_bitmap == Some(Id::CF_DIB) {
        kept.retain(|format| format.id() != Id::CF_DIBV5);
    }
    kept
}

#[cfg(any(windows, test))]
pub(crate) fn checked<'data>(id: Id, response: FormatDataResponse<'data>) -> FormatDataResponse<'data> {
    if id != Id::CF_UNICODETEXT || response.is_error() {
        return response;
    }
    let bytes = response.data();
    let mut text = Vec::new();
    for pair in bytes.chunks_exact(2).take(524_289) {
        let unit = u16::from_le_bytes([pair[0], pair[1]]);
        if unit == 0 {
            if let Ok(value) = String::from_utf16(&text) {
                return FormatDataResponse::new_unicode_string(&value);
            }
            break;
        }
        text.push(unit);
    }
    FormatDataResponse::new_error()
}

#[cfg(test)]
mod tests {
    use super::*;
    use ironrdp_cliprdr::pdu::{FileDescriptor, PackedFileList};

    #[test]
    fn a_dibv5_synthesized_from_the_remote_dib_is_not_taken() {
        let named = |id: u32, name: &'static str| ClipboardFormat::new(Id::new(id)).with_name(ClipboardFormatName::new(name));
        // 远端 .NET 程序复制的图片：rdpclip 列出 System.Drawing.Bitmap、CF_DIB、CF_DIBV5（实机上看到的顺序）。
        let remote = [named(49498, "System.Drawing.Bitmap"), ClipboardFormat::new(Id::CF_DIB), ClipboardFormat::new(Id::CF_DIBV5)];
        assert_eq!(inbound_formats(&remote).iter().map(ClipboardFormat::id).collect::<Vec<_>>(), [Id::CF_DIB]);
        // 程序自己先放的是 CF_DIBV5：那份是原始数据，两个都留。
        let original = [ClipboardFormat::new(Id::CF_DIBV5), ClipboardFormat::new(Id::CF_DIB), ClipboardFormat::new(Id::CF_UNICODETEXT)];
        assert_eq!(inbound_formats(&original).iter().map(ClipboardFormat::id).collect::<Vec<_>>(), [Id::CF_DIBV5, Id::CF_DIB, Id::CF_UNICODETEXT]);
        assert_eq!(inbound_formats(&[ClipboardFormat::new(Id::CF_DIBV5)]).len(), 1);
    }

    #[test]
    fn audio_latency_defaults_and_bounds() {
        for (latency_ms, expected) in [(None, 60), (Some(0), 40), (Some(160), 160), (Some(u16::MAX), 300)] {
            assert_eq!(Channels { latency_ms, ..Default::default() }.latency().as_millis(), expected);
        }
    }

    #[test]
    fn unicode_text_round_trip_limit_and_padding() {
        let check = |response| checked(Id::CF_UNICODETEXT, response);
        let value = "中😀\r\n";
        assert_eq!(check(FormatDataResponse::new_unicode_string(value)).to_unicode_string().unwrap(), value);
        let full = "😀".repeat(262_144);
        assert!(!check(FormatDataResponse::new_unicode_string(&full)).is_error());
        assert!(check(FormatDataResponse::new_unicode_string(&(full + "字"))).is_error());
        assert!(check(FormatDataResponse::new_data(vec![0, 0xd8, 0, 0])).is_error());
        assert!(check(FormatDataResponse::new_data(vec![65, 0, 0])).is_error());
        assert_eq!(check(FormatDataResponse::new_data(vec![65, 0, 0, 0, 1, 2])).data(), &[65, 0, 0, 0]);
    }

    #[test]
    fn dib_and_file_group_descriptor_round_trip() {
        assert!(supported(&ClipboardFormat::new(Id::CF_DIB)));
        assert!(supported(&ClipboardFormat::new(Id::CF_DIBV5)));
        assert!(!supported(&ClipboardFormat::new(Id::CF_TEXT)));
        assert!(supported(&ClipboardFormat::new(Id(0xc001)).with_name(ClipboardFormatName::FILE_LIST)));
        let list = PackedFileList { files: vec![FileDescriptor::new("目录\\中文.txt").with_file_size(1), FileDescriptor::new("large.bin").with_file_size(1 << 33)] };
        let encoded = FormatDataResponse::new_file_list(&list).unwrap();
        assert_eq!(encoded.to_file_list().unwrap(), list);
        assert!(FormatDataResponse::new_data(&encoded.data()[..12]).to_file_list().is_err());
    }
}
