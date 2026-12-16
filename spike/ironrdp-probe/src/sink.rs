//! 画面出口的最小形状。
//!
//! 设计文档第 13、14 条要求“第一天抽象 FrameSink”。这里只放探针用得到的那一点：
//! 引擎每处理完一批更新，把合成后的帧缓冲和脏矩形交给出口。Windows 壳把脏矩形经二进制 IPC
//! 送进 WebView2，Mac 壳把脏矩形拷进 IOSurface；两者都不该拿到整帧拷贝。

use ironrdp::pdu::geometry::{InclusiveRectangle, Rectangle as _};
use ironrdp::session::image::DecodedImage;

pub trait FrameSink {
    /// `framebuffer` 是整块合成后的 RGBA 帧缓冲，`dirty` 是这次变了的区域（闭区间坐标）。
    fn present(&mut self, framebuffer: &DecodedImage, dirty: &InclusiveRectangle);
}

/// 只计数的出口：用来回答“一帧到底传了多少像素”。
#[derive(Default, Debug)]
pub struct CountingSink {
    pub updates: usize,
    pub dirty_pixels: u64,
    pub framebuffer_pixels: u64,
}

impl FrameSink for CountingSink {
    fn present(&mut self, framebuffer: &DecodedImage, dirty: &InclusiveRectangle) {
        self.updates += 1;
        self.dirty_pixels += u64::from(dirty.width()) * u64::from(dirty.height());
        self.framebuffer_pixels = u64::from(framebuffer.width()) * u64::from(framebuffer.height());
    }
}
