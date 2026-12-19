//! 壳与核心之间的输入线格式（二进制，小端）。Windows 版的界面在 WebView 里，键鼠事件和帧回执
//! 成批经一条二进制调用送到 Rust 这一侧，不走 JSON。
//!
//! 一批是若干条定长记录，每条 8 字节：
//!
//! ```text
//! 偏移  长度  内容
//! 0     1     类型
//! 1     1     标志
//! 2     2     a
//! 4     2     b
//! 6     2     c（保留，0）
//!
//! 类型 1 键盘      标志 bit0 = 按下，bit1 = E0 前缀；a = 扫描码（Set 1）
//! 类型 2 鼠标移动  a = x，b = y（远端桌面像素坐标）
//! 类型 3 鼠标键    标志 bit0 = 按下；a = 0 左、1 中、2 右、3 后退、4 前进
//! 类型 4 滚轮      标志 bit0 = 横向；a = 滚动量（有符号 16 位，120 为一格，正数向上或向右）
//! 类型 5 松开全部
//! 类型 6 字符      标志 bit0 = 按下；a、b = Unicode 标量值的低、高 16 位
//! 类型 7 帧回执    a、b = 帧序号的低、高 16 位
//! ```

use crate::engine::{InputEvent, MouseButton};

pub const RECORD_LEN: usize = 8;

/// 一条记录解出来的东西。
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ShellMessage {
    Input(InputEvent),
    /// 界面已经把这个序号的帧画上去了。
    FrameAck(u32),
}

/// 解一批记录。长度不是 8 的倍数、类型不认识或取值不合法时整批拒绝。
pub fn decode(bytes: &[u8]) -> Result<Vec<ShellMessage>, String> {
    if bytes.len() % RECORD_LEN != 0 {
        return Err(format!("input batch length {} is not a multiple of {RECORD_LEN}", bytes.len()));
    }
    let mut messages = Vec::with_capacity(bytes.len() / RECORD_LEN);
    for record in bytes.chunks_exact(RECORD_LEN) {
        let (kind, flags) = (record[0], record[1]);
        let a = u16::from_le_bytes([record[2], record[3]]);
        let b = u16::from_le_bytes([record[4], record[5]]);
        let wide = u32::from(a) | u32::from(b) << 16;
        let pressed = flags & 1 != 0;
        messages.push(match kind {
            1 => ShellMessage::Input(InputEvent::Key { code: u8::try_from(a).map_err(|_| format!("scancode {a:#x} out of range"))?, extended: flags & 2 != 0, pressed }),
            2 => ShellMessage::Input(InputEvent::MouseMove { x: a, y: b }),
            3 => ShellMessage::Input(InputEvent::MouseButton {
                button: match a {
                    0 => MouseButton::Left,
                    1 => MouseButton::Middle,
                    2 => MouseButton::Right,
                    3 => MouseButton::X1,
                    4 => MouseButton::X2,
                    other => return Err(format!("unknown mouse button {other}")),
                },
                pressed,
            }),
            4 => ShellMessage::Input(InputEvent::Wheel { horizontal: flags & 1 != 0, delta: a.cast_signed() }),
            5 => ShellMessage::Input(InputEvent::ReleaseAll),
            6 => ShellMessage::Input(InputEvent::Unicode { character: char::from_u32(wide).ok_or_else(|| format!("{wide:#x} is not a Unicode scalar value"))?, pressed }),
            7 => ShellMessage::FrameAck(wide),
            other => return Err(format!("unknown input record type {other}")),
        });
    }
    Ok(messages)
}

/// 把包补零到至少 `minimum` 字节。帧包与光标包的接收方按包头里的数量解析，多出来的尾部会被忽略。
pub fn pad(packet: &mut Vec<u8>, minimum: usize) {
    if packet.len() < minimum {
        packet.resize(minimum, 0);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn record(kind: u8, flags: u8, a: u16, b: u16) -> [u8; 8] {
        let (a, b) = (a.to_le_bytes(), b.to_le_bytes());
        [kind, flags, a[0], a[1], b[0], b[1], 0, 0]
    }

    #[test]
    fn ime_physical_keys_and_committed_unicode_stay_distinct() {
        let batch = [record(1, 1, 0x31, 0), record(1, 0, 0x31, 0), record(6, 1, 0x4e2d, 0), record(6, 0, 0xf600, 1)].concat();
        assert_eq!(decode(&batch).unwrap(), vec![
            ShellMessage::Input(InputEvent::Key { code: 0x31, extended: false, pressed: true }),
            ShellMessage::Input(InputEvent::Key { code: 0x31, extended: false, pressed: false }),
            ShellMessage::Input(InputEvent::Unicode { character: '中', pressed: true }),
            ShellMessage::Input(InputEvent::Unicode { character: '😀', pressed: false }),
        ]);
        assert!(decode(&record(6, 1, 0xd800, 0)).is_err());
    }

    #[test]
    fn every_record_type_decodes() {
        let batch: Vec<u8> = [
            record(1, 0b01, 0x1e, 0),
            record(1, 0b10, 0x1d, 0),
            record(2, 0, 1919, 1079),
            record(3, 1, 2, 0),
            record(3, 0, 4, 0),
            record(4, 0, (-120i16).cast_unsigned(), 0),
            record(4, 1, 240, 0),
            record(5, 0, 0, 0),
            record(6, 1, 0x4e2d, 0),
            record(6, 0, 0xf600, 0x0001),
            record(7, 0, 0x5678, 0x1234),
        ]
        .concat();
        assert_eq!(
            decode(&batch).unwrap(),
            vec![
                ShellMessage::Input(InputEvent::Key { code: 0x1e, extended: false, pressed: true }),
                ShellMessage::Input(InputEvent::Key { code: 0x1d, extended: true, pressed: false }),
                ShellMessage::Input(InputEvent::MouseMove { x: 1919, y: 1079 }),
                ShellMessage::Input(InputEvent::MouseButton { button: MouseButton::Right, pressed: true }),
                ShellMessage::Input(InputEvent::MouseButton { button: MouseButton::X2, pressed: false }),
                ShellMessage::Input(InputEvent::Wheel { horizontal: false, delta: -120 }),
                ShellMessage::Input(InputEvent::Wheel { horizontal: true, delta: 240 }),
                ShellMessage::Input(InputEvent::ReleaseAll),
                ShellMessage::Input(InputEvent::Unicode { character: '中', pressed: true }),
                ShellMessage::Input(InputEvent::Unicode { character: '😀', pressed: false }),
                ShellMessage::FrameAck(0x1234_5678),
            ]
        );
        assert_eq!(decode(&[]).unwrap(), vec![]);
    }

    #[test]
    fn malformed_batches_are_rejected_whole() {
        assert!(decode(&[1, 1, 0x1e]).is_err(), "长度不是 8 的倍数");
        assert!(decode(&record(9, 0, 0, 0)).is_err(), "不认识的类型");
        assert!(decode(&record(1, 1, 0x100, 0)).is_err(), "扫描码超出一个字节");
        assert!(decode(&record(3, 1, 5, 0)).is_err(), "不认识的鼠标键");
        assert!(decode(&record(6, 1, 0xd800, 0)).is_err(), "不是合法的 Unicode 标量值");
        // 一条坏记录让整批作废，前面的好记录也不生效。
        let batch = [record(2, 0, 1, 1), record(9, 0, 0, 0)].concat();
        assert!(decode(&batch).is_err());
    }

    #[test]
    fn padding_only_grows_short_packets() {
        let mut short = vec![1, 2, 3];
        pad(&mut short, 8);
        assert_eq!(short, vec![1, 2, 3, 0, 0, 0, 0, 0]);
        let mut long = vec![7; 16];
        pad(&mut long, 8);
        assert_eq!(long, vec![7; 16]);
    }
}
