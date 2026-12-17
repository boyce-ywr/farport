//! 帧缓冲、脏矩形合并与画面出口。
//!
//! 引擎每秒可能交出上万个小矩形（实测全屏动画走 RemoteFX Progressive 时约 1.1 万个，每个约
//! 64×64）。逐个送给界面是不行的：这里把它们贴进一块本地帧缓冲，只记“哪里脏了”，由会话按
//! 固定节拍取一次“这一帧”——少数几个合并后的矩形，或者脏得太多时直接整帧。

/// 帧缓冲里的一块区域，左上角坐标加宽高。
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Rect {
    pub x: u16,
    pub y: u16,
    pub width: u16,
    pub height: u16,
}

impl Rect {
    pub fn area(&self) -> u64 {
        u64::from(self.width) * u64::from(self.height)
    }

    fn right(&self) -> u32 {
        u32::from(self.x) + u32::from(self.width)
    }

    fn bottom(&self) -> u32 {
        u32::from(self.y) + u32::from(self.height)
    }

    /// 两块相交或贴边（合并后不会多出面积太多）。
    fn touches(&self, other: &Rect) -> bool {
        u32::from(self.x) <= other.right()
            && u32::from(other.x) <= self.right()
            && u32::from(self.y) <= other.bottom()
            && u32::from(other.y) <= self.bottom()
    }

    /// 相交或贴边，而且并起来多出的面积不超过两块之和的一半。
    fn merges_cheaply(&self, other: &Rect) -> bool {
        let separate = self.area() + other.area();
        self.touches(other) && self.union(other).area() <= separate + separate / 2
    }

    fn union(&self, other: &Rect) -> Rect {
        let x = self.x.min(other.x);
        let y = self.y.min(other.y);
        let right = self.right().max(other.right());
        let bottom = self.bottom().max(other.bottom());
        Rect { x, y, width: (right - u32::from(x)) as u16, height: (bottom - u32::from(y)) as u16 }
    }
}

/// 脏区域用多大的格子记。和 RemoteFX 的瓦片一样大，服务器的更新大多正好落在格子上。
const TILE: u16 = 64;
/// 精确矩形最多记这么多个，再多就退到按格子记。
const EXACT_LIMIT: usize = 12;
/// 一帧里脏面积超过整帧的这个比例就发整帧（分子/分母）。
const FULL_FRAME_RATIO: (u64, u64) = (1, 2);

/// 本地帧缓冲。像素是 `0x00RRGGBB`，小端机器上按字节看是 B、G、R、0，
/// Windows 的 WebGL 着色器和 Mac 的 BGRA IOSurface 都能直接用，不用逐像素转换。
pub struct Framebuffer {
    width: u16,
    height: u16,
    pixels: Vec<u32>,
    /// 少量更新时记精确矩形。
    exact: Vec<Rect>,
    /// 更新多了以后按格子记：每个格子一位。
    tiles: Vec<bool>,
    tiled: bool,
    /// 下一帧必须是整帧（尺寸刚变、暂停后恢复、界面要求重画）。
    full: bool,
}

impl Framebuffer {
    pub fn new() -> Self {
        Self { width: 0, height: 0, pixels: Vec::new(), exact: Vec::new(), tiles: Vec::new(), tiled: false, full: false }
    }

    pub fn width(&self) -> u16 {
        self.width
    }

    pub fn height(&self) -> u16 {
        self.height
    }

    pub fn pixels(&self) -> &[u32] {
        &self.pixels
    }

    fn tile_columns(&self) -> usize {
        usize::from(self.width.div_ceil(TILE))
    }

    /// 换尺寸：内容清空，下一帧发整帧。
    pub fn resize(&mut self, width: u16, height: u16) {
        if width == self.width && height == self.height {
            return;
        }
        self.width = width;
        self.height = height;
        self.pixels = vec![0; usize::from(width) * usize::from(height)];
        self.tiles = vec![false; usize::from(width.div_ceil(TILE)) * usize::from(height.div_ceil(TILE))];
        self.exact.clear();
        self.tiled = false;
        self.full = true;
    }

    /// 贴一块更新。`pixels` 是 `rect.width * rect.height` 个紧密排列的像素。
    /// 越界或长度不符时返回 false，什么都不改。
    pub fn blit(&mut self, rect: Rect, pixels: &[u32]) -> bool {
        let (width, height) = (usize::from(rect.width), usize::from(rect.height));
        if width == 0
            || height == 0
            || rect.right() > u32::from(self.width)
            || rect.bottom() > u32::from(self.height)
            || pixels.len() != width * height
        {
            return false;
        }
        let stride = usize::from(self.width);
        for (row, source) in pixels.chunks_exact(width).enumerate() {
            let start = (usize::from(rect.y) + row) * stride + usize::from(rect.x);
            self.pixels[start..start + width].copy_from_slice(source);
        }
        self.mark(rect);
        true
    }

    fn mark(&mut self, rect: Rect) {
        if self.full {
            return;
        }
        if !self.tiled {
            // 和已有的某块相交或贴边、并起来又不带进大片干净区域，就并进去；否则新开一块。
            if let Some(existing) = self.exact.iter_mut().find(|existing| existing.merges_cheaply(&rect)) {
                *existing = existing.union(&rect);
                return;
            }
            if self.exact.len() < EXACT_LIMIT {
                self.exact.push(rect);
                return;
            }
            self.tiled = true;
            for existing in std::mem::take(&mut self.exact) {
                self.mark_tiles(existing);
            }
        }
        self.mark_tiles(rect);
    }

    fn mark_tiles(&mut self, rect: Rect) {
        let columns = self.tile_columns();
        let (first_column, last_column) = (usize::from(rect.x / TILE), ((rect.right() - 1) / u32::from(TILE)) as usize);
        let (first_row, last_row) = (usize::from(rect.y / TILE), ((rect.bottom() - 1) / u32::from(TILE)) as usize);
        for row in first_row..=last_row {
            self.tiles[row * columns + first_column..=row * columns + last_column].fill(true);
        }
    }

    /// 下一帧发整帧。
    pub fn invalidate(&mut self) {
        if self.width > 0 && self.height > 0 {
            self.full = true;
        }
    }

    pub fn is_dirty(&self) -> bool {
        self.full || self.tiled || !self.exact.is_empty()
    }

    /// 取走这一帧的脏区域并清空记录。返回 `(是否整帧, 矩形列表)`；没有脏区域时列表为空。
    pub fn take_dirty(&mut self) -> (bool, Vec<Rect>) {
        let whole = Rect { x: 0, y: 0, width: self.width, height: self.height };
        if self.full {
            self.reset_dirty();
            return (true, vec![whole]);
        }
        let mut rects = if self.tiled { self.tile_runs() } else { std::mem::take(&mut self.exact) };
        self.reset_dirty();
        // 贴边合并可能让原本分开的两块连到一起，再并一轮。
        merge_touching(&mut rects);
        let area: u64 = rects.iter().map(Rect::area).sum();
        if area * FULL_FRAME_RATIO.1 > whole.area() * FULL_FRAME_RATIO.0 {
            return (true, vec![whole]);
        }
        (false, rects)
    }

    fn reset_dirty(&mut self) {
        self.full = false;
        self.tiled = false;
        self.exact.clear();
        self.tiles.fill(false);
    }

    /// 把脏格子并成矩形：每行取连续的一段，上下两行的段左右一致就接成一块。
    fn tile_runs(&self) -> Vec<Rect> {
        let columns = self.tile_columns();
        let rows = if columns == 0 { 0 } else { self.tiles.len() / columns };
        let mut finished: Vec<Rect> = Vec::new();
        // 上一行里还能往下接的段：(起始列, 结束列（不含）, finished 里的下标)。
        let mut open: Vec<(usize, usize, usize)> = Vec::new();
        for row in 0..rows {
            let mut next_open = Vec::new();
            let mut column = 0;
            while column < columns {
                if !self.tiles[row * columns + column] {
                    column += 1;
                    continue;
                }
                let start = column;
                while column < columns && self.tiles[row * columns + column] {
                    column += 1;
                }
                let y = row as u16 * TILE;
                let height = TILE.min(self.height - y);
                match open.iter().find(|(from, to, _)| *from == start && *to == column) {
                    Some(&(_, _, index)) => {
                        finished[index].height += height;
                        next_open.push((start, column, index));
                    }
                    None => {
                        let x = start as u16 * TILE;
                        let width = ((column as u32 * u32::from(TILE)).min(u32::from(self.width)) - u32::from(x)) as u16;
                        finished.push(Rect { x, y, width, height });
                        next_open.push((start, column, finished.len() - 1));
                    }
                }
            }
            open = next_open;
        }
        finished
    }

    /// 把 `rect` 的像素按行追加到 `out`（小端字节，B、G、R、0）。
    pub fn copy_rect_bytes(&self, rect: &Rect, out: &mut Vec<u8>) {
        let stride = usize::from(self.width);
        let width = usize::from(rect.width);
        out.reserve(width * usize::from(rect.height) * 4);
        for row in 0..usize::from(rect.height) {
            let start = (usize::from(rect.y) + row) * stride + usize::from(rect.x);
            let line = &self.pixels[start..start + width];
            if cfg!(target_endian = "little") {
                // SAFETY: u32 没有填充位，对齐要求比 u8 严；长度按字节算正好是 4 倍。
                out.extend_from_slice(unsafe { core::slice::from_raw_parts(line.as_ptr().cast::<u8>(), line.len() * 4) });
            } else {
                for pixel in line {
                    out.extend_from_slice(&pixel.to_le_bytes());
                }
            }
        }
    }
}

impl Default for Framebuffer {
    fn default() -> Self {
        Self::new()
    }
}

fn merge_touching(rects: &mut Vec<Rect>) {
    let mut index = 0;
    while index < rects.len() {
        let mut merged = false;
        let mut other = index + 1;
        while other < rects.len() {
            if rects[index].merges_cheaply(&rects[other]) {
                rects[index] = rects[index].union(&rects[other]);
                rects.swap_remove(other);
                merged = true;
                continue;
            }
            other += 1;
        }
        if !merged {
            index += 1;
        }
    }
}

/// 交给画面出口的一帧：整块帧缓冲，加上这一帧变了的区域。
pub struct Frame<'a> {
    /// 从 1 开始递增，界面用它回执，会话据此限流。
    pub sequence: u32,
    /// 为真时 `rects` 只有一块，覆盖整个帧缓冲；界面应按帧缓冲尺寸重建纹理。
    pub full: bool,
    pub rects: &'a [Rect],
    pub framebuffer: &'a Framebuffer,
}

/// 画面出口。Windows 壳的实现把一帧打成二进制包发给 WebView，Mac 壳的实现经 C ABI 回调交给 Swift。
///
/// 两个方法都在会话线程上调用，不能长时间阻塞。
pub trait FrameSink: Send {
    /// 出口现在收不收帧。返回 false 时会话跳过这一拍，脏区域留着下次一起发——界面跟不上时
    /// 自然降帧，而不是在通道里越积越多。
    fn ready(&mut self) -> bool {
        true
    }

    fn present(&mut self, frame: &Frame<'_>);
}

/// 帧包的类型字节。同一条二进制通道上还会有光标包。
pub const PACKET_FRAME: u8 = 1;
pub const PACKET_POINTER: u8 = 2;
/// 帧包头长度。头和矩形表都是 4 的倍数，像素数据因此按 4 字节对齐。
pub const FRAME_HEADER_LEN: usize = 16;

/// 把一帧打成二进制包（小端）：
///
/// ```text
/// 偏移  长度  内容
/// 0     1     类型，固定 1
/// 1     1     标志，bit0 = 整帧
/// 2     2     矩形个数 n
/// 4     4     序号
/// 8     2     帧缓冲宽
/// 10    2     帧缓冲高
/// 12    4     保留，0
/// 16    8n    每个矩形：x、y、宽、高，各 2 字节
/// 16+8n       像素：按矩形顺序，每个矩形 宽×高×4 字节，逐行，每像素 B、G、R、0
/// ```
pub fn encode_frame_packet(frame: &Frame<'_>, out: &mut Vec<u8>) {
    out.clear();
    let pixels: u64 = frame.rects.iter().map(Rect::area).sum();
    out.reserve(FRAME_HEADER_LEN + frame.rects.len() * 8 + pixels as usize * 4);
    out.push(PACKET_FRAME);
    out.push(u8::from(frame.full));
    out.extend_from_slice(&(frame.rects.len() as u16).to_le_bytes());
    out.extend_from_slice(&frame.sequence.to_le_bytes());
    out.extend_from_slice(&frame.framebuffer.width().to_le_bytes());
    out.extend_from_slice(&frame.framebuffer.height().to_le_bytes());
    out.extend_from_slice(&[0; 4]);
    for rect in frame.rects {
        for value in [rect.x, rect.y, rect.width, rect.height] {
            out.extend_from_slice(&value.to_le_bytes());
        }
    }
    for rect in frame.rects {
        frame.framebuffer.copy_rect_bytes(rect, out);
    }
}

/// 光标包（小端）：
///
/// ```text
/// 0     1     类型，固定 2
/// 1     1     形态：0 = 系统默认箭头，1 = 隐藏，2 = 位图
/// 2     2     保留
/// 4     2     宽        （仅位图）
/// 6     2     高
/// 8     2     热点 x
/// 10    2     热点 y
/// 12          宽×高×4 字节 RGBA（未预乘）
/// ```
pub fn encode_pointer_packet(pointer: &crate::engine::Pointer, out: &mut Vec<u8>) {
    use crate::engine::Pointer;
    out.clear();
    out.push(PACKET_POINTER);
    match pointer {
        Pointer::Default => out.extend_from_slice(&[0, 0, 0]),
        Pointer::Hidden => out.extend_from_slice(&[1, 0, 0]),
        Pointer::Bitmap { width, height, hotspot_x, hotspot_y, rgba } => {
            out.extend_from_slice(&[2, 0, 0]);
            for value in [*width, *height, *hotspot_x, *hotspot_y] {
                out.extend_from_slice(&value.to_le_bytes());
            }
            out.extend_from_slice(rgba);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn rect(x: u16, y: u16, width: u16, height: u16) -> Rect {
        Rect { x, y, width, height }
    }

    fn painted(framebuffer: &mut Framebuffer, area: Rect, color: u32) {
        let pixels = vec![color; usize::from(area.width) * usize::from(area.height)];
        assert!(framebuffer.blit(area, &pixels));
    }

    #[test]
    fn the_first_frame_after_a_size_change_is_a_full_frame() {
        let mut framebuffer = Framebuffer::new();
        framebuffer.resize(640, 480);
        painted(&mut framebuffer, rect(10, 10, 4, 4), 0x00ff_0000);
        let (full, rects) = framebuffer.take_dirty();
        assert!(full);
        assert_eq!(rects, vec![rect(0, 0, 640, 480)]);
        assert!(!framebuffer.is_dirty());
        assert_eq!(framebuffer.take_dirty(), (false, vec![]));
    }

    #[test]
    fn a_small_update_is_sent_as_its_exact_rectangle() {
        let mut framebuffer = Framebuffer::new();
        framebuffer.resize(1920, 1080);
        framebuffer.take_dirty();
        painted(&mut framebuffer, rect(100, 200, 2, 16), 0x0012_3456);
        let (full, rects) = framebuffer.take_dirty();
        assert!(!full);
        assert_eq!(rects, vec![rect(100, 200, 2, 16)]);
        assert_eq!(framebuffer.pixels()[200 * 1920 + 100], 0x0012_3456);
        assert_eq!(framebuffer.pixels()[200 * 1920 + 102], 0);
    }

    #[test]
    fn adjacent_tiles_collapse_into_one_rectangle() {
        let mut framebuffer = Framebuffer::new();
        framebuffer.resize(1920, 1080);
        framebuffer.take_dirty();
        // 一个 320×192 的窗口区域，由 15 个 64×64 的瓦片拼成，像服务器实际发的那样一块一块来。
        for row in 0..3 {
            for column in 0..5 {
                painted(&mut framebuffer, rect(640 + column * 64, 256 + row * 64, 64, 64), 0x00ab_cdef);
            }
        }
        let (full, rects) = framebuffer.take_dirty();
        assert!(!full);
        assert_eq!(rects, vec![rect(640, 256, 320, 192)]);
    }

    #[test]
    fn many_scattered_updates_fall_back_to_the_tile_grid_and_stay_bounded() {
        let mut framebuffer = Framebuffer::new();
        framebuffer.resize(1920, 1080);
        framebuffer.take_dirty();
        // 40 个互不相邻的小块：精确矩形记不下，退到按格子记。
        for index in 0..40u16 {
            let (x, y) = ((index % 8) * 200 + 10, (index / 8) * 200 + 10);
            painted(&mut framebuffer, rect(x, y, 8, 8), 0x0000_ff00);
        }
        let (full, rects) = framebuffer.take_dirty();
        assert!(!full);
        assert_eq!(rects.len(), 40);
        // 每个小块最多压到两个格子上。
        assert!(rects.iter().map(Rect::area).sum::<u64>() <= 40 * 2 * 64 * 64);
        // 每块都落在帧缓冲内，且盖住了原来的小块。
        for index in 0..40u16 {
            let (x, y) = ((index % 8) * 200 + 10, (index / 8) * 200 + 10);
            assert!(rects.iter().any(|r| r.x <= x && r.y <= y && r.right() >= u32::from(x) + 8 && r.bottom() >= u32::from(y) + 8));
        }
    }

    #[test]
    fn tiles_at_the_edge_are_clipped_to_the_framebuffer() {
        let mut framebuffer = Framebuffer::new();
        framebuffer.resize(100, 70);
        framebuffer.take_dirty();
        for index in 0..20u16 {
            painted(&mut framebuffer, rect(90 + (index % 2) * 5, 66, 3, 3), 1);
            painted(&mut framebuffer, rect((index * 4) % 20, (index * 3) % 20, 1, 1), 1);
        }
        let (_, rects) = framebuffer.take_dirty();
        for r in &rects {
            assert!(r.right() <= 100 && r.bottom() <= 70, "{r:?} 越界");
        }
    }

    #[test]
    fn more_than_half_the_frame_dirty_becomes_a_full_frame() {
        let mut framebuffer = Framebuffer::new();
        framebuffer.resize(1024, 768);
        framebuffer.take_dirty();
        painted(&mut framebuffer, rect(0, 0, 1024, 400), 7);
        let (full, rects) = framebuffer.take_dirty();
        assert!(full);
        assert_eq!(rects, vec![rect(0, 0, 1024, 768)]);

        painted(&mut framebuffer, rect(0, 0, 1024, 380), 7);
        let (full, rects) = framebuffer.take_dirty();
        assert!(!full);
        assert_eq!(rects, vec![rect(0, 0, 1024, 380)]);
    }

    #[test]
    fn out_of_bounds_or_mismatched_updates_are_rejected() {
        let mut framebuffer = Framebuffer::new();
        framebuffer.resize(64, 64);
        framebuffer.take_dirty();
        assert!(!framebuffer.blit(rect(60, 0, 8, 8), &[0; 64]));
        assert!(!framebuffer.blit(rect(0, 0, 8, 8), &[0; 63]));
        assert!(!framebuffer.blit(rect(0, 0, 0, 8), &[]));
        assert!(!framebuffer.is_dirty());
    }

    #[test]
    fn invalidate_forces_a_full_frame_even_without_new_pixels() {
        let mut framebuffer = Framebuffer::new();
        framebuffer.invalidate();
        assert!(!framebuffer.is_dirty(), "还没有尺寸时没有可发的整帧");
        framebuffer.resize(320, 200);
        framebuffer.take_dirty();
        framebuffer.invalidate();
        assert_eq!(framebuffer.take_dirty(), (true, vec![rect(0, 0, 320, 200)]));
    }

    #[test]
    fn the_frame_packet_layout_matches_the_documented_one() {
        let mut framebuffer = Framebuffer::new();
        framebuffer.resize(8, 4);
        framebuffer.take_dirty();
        painted(&mut framebuffer, rect(1, 1, 2, 2), 0x00aa_bbcc);
        painted(&mut framebuffer, rect(6, 0, 1, 1), 0x0011_2233);
        let (full, rects) = framebuffer.take_dirty();
        let mut packet = vec![0xff; 3];
        encode_frame_packet(&Frame { sequence: 0x0102_0304, full, rects: &rects, framebuffer: &framebuffer }, &mut packet);

        assert_eq!(packet[0], PACKET_FRAME);
        assert_eq!(packet[1], 0, "不是整帧");
        assert_eq!(u16::from_le_bytes([packet[2], packet[3]]), 2);
        assert_eq!(u32::from_le_bytes(packet[4..8].try_into().unwrap()), 0x0102_0304);
        assert_eq!(u16::from_le_bytes([packet[8], packet[9]]), 8);
        assert_eq!(u16::from_le_bytes([packet[10], packet[11]]), 4);
        let table: Vec<u16> = packet[16..32].chunks(2).map(|pair| u16::from_le_bytes([pair[0], pair[1]])).collect();
        assert_eq!(table, vec![1, 1, 2, 2, 6, 0, 1, 1]);
        // 像素：第一个矩形 4 个像素，第二个 1 个；每像素 B、G、R、0。
        assert_eq!(packet.len(), 32 + 4 * 4 + 4);
        assert_eq!(&packet[32..36], &[0xcc, 0xbb, 0xaa, 0x00]);
        assert_eq!(&packet[48..52], &[0x33, 0x22, 0x11, 0x00]);
        assert_eq!((FRAME_HEADER_LEN + rects.len() * 8) % 4, 0, "像素数据按 4 字节对齐");
    }

    #[test]
    fn a_1080p_full_frame_packet_is_about_8_megabytes() {
        let mut framebuffer = Framebuffer::new();
        framebuffer.resize(1920, 1080);
        let (full, rects) = framebuffer.take_dirty();
        let mut packet = Vec::new();
        encode_frame_packet(&Frame { sequence: 1, full, rects: &rects, framebuffer: &framebuffer }, &mut packet);
        assert_eq!(packet[1], 1);
        assert_eq!(packet.len(), 16 + 8 + 1920 * 1080 * 4);
    }
}
