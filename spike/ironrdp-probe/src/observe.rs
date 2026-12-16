//! 抓实机协商结果用的两样东西。
//!
//! 高层客户端把 EGFX 的处理器藏在内部，壳拿不到“协商到哪个版本、来了哪种编码”。探针从两处取：
//!
//! - [`EgfxLog`]：一个 tracing 层，只听 `ironrdp_egfx` 的日志，把协商结果和各类更新的次数记下来；
//! - [`CountingDecoder`]：包在 H.264 解码器外面，记解码次数、字节数与耗时。

use core::fmt::Write as _;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Instant;

use ironrdp_egfx::decode::{DecodeStatus, DecodedFrame, DecodedPicture, DecoderResult, H264Decoder, Yuv420Frame};
use tracing::field::{Field, Visit};

#[derive(Default, Debug)]
pub struct EgfxObserved {
    /// “Advertising EGFX capabilities” 那一行：客户端通告时带不带 AVC420/AVC444。
    pub advertised: Option<String>,
    /// “EGFX capabilities confirmed” 那一行：服务器确认的版本与能力。
    pub confirmed: Option<String>,
    pub start_frames: u64,
    /// WireToSurface2，即 RemoteFX Progressive。
    pub progressive_updates: u64,
    pub avc444_updates: u64,
    /// AVC444 更新按子流类型分：只有主视图（亮度+4:2:0 色度）、只有辅助视图（补齐色度）、两个都有。
    /// 后两种出现过，才说明“双流合成”真的跑到了。
    pub avc444_luma_only: u64,
    pub avc444_chroma_only: u64,
    pub avc444_both: u64,
    pub surfaces_created: u64,
    pub warnings: Vec<String>,
}

#[derive(Clone, Default)]
pub struct EgfxLog(pub Arc<Mutex<EgfxObserved>>);

#[derive(Default)]
struct Fields {
    message: String,
    rest: String,
}

impl Visit for Fields {
    fn record_debug(&mut self, field: &Field, value: &dyn core::fmt::Debug) {
        if field.name() == "message" {
            let _ = write!(self.message, "{value:?}");
        } else {
            let _ = write!(self.rest, " {}={value:?}", field.name());
        }
    }

    fn record_u64(&mut self, field: &Field, value: u64) {
        // 能力版本是 0x000A0701 这种形状，十六进制才看得懂。
        if field.name() == "version" {
            let _ = write!(self.rest, " version=0x{value:08x}");
        } else {
            let _ = write!(self.rest, " {}={value}", field.name());
        }
    }
}

impl<S: tracing::Subscriber> tracing_subscriber::Layer<S> for EgfxLog {
    fn on_event(&self, event: &tracing::Event<'_>, _: tracing_subscriber::layer::Context<'_, S>) {
        if !event.metadata().target().starts_with("ironrdp_egfx") {
            return;
        }
        let mut fields = Fields::default();
        event.record(&mut fields);
        let mut observed = self.0.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
        match fields.message.as_str() {
            "Advertising EGFX capabilities" => observed.advertised = Some(fields.rest.trim().to_owned()),
            "EGFX capabilities confirmed" => observed.confirmed = Some(fields.rest.trim().to_owned()),
            "StartFrame" => observed.start_frames += 1,
            "WireToSurface2 (progressive codec)" => observed.progressive_updates += 1,
            "AVC444 update" => {
                observed.avc444_updates += 1;
                // encoding 字段是 bitflags 的 Debug 输出：Encoding(LUMA)、Encoding(CHROMA)，两个都有时是 Encoding(0x0)。
                if fields.rest.contains("LUMA") {
                    observed.avc444_luma_only += 1;
                } else if fields.rest.contains("CHROMA") {
                    observed.avc444_chroma_only += 1;
                } else {
                    observed.avc444_both += 1;
                }
            }
            "Surface created" => observed.surfaces_created += 1,
            message if *event.metadata().level() <= tracing::Level::WARN && observed.warnings.len() < 8 => {
                observed.warnings.push(format!("{message}{}", fields.rest));
            }
            _ => {}
        }
    }
}

#[derive(Default, Debug)]
pub struct DecodeStats {
    pub decoders_created: AtomicU64,
    pub pictures: AtomicU64,
    pub bytes: AtomicU64,
    pub errors: AtomicU64,
    pub total_micros: AtomicU64,
    pub max_micros: AtomicU64,
}

pub struct CountingDecoder {
    inner: Box<dyn H264Decoder>,
    stats: Arc<DecodeStats>,
    /// 为假时对图形管线谎称“不返回 YUV 平面”，客户端就不通告 AVC444，用来单独验证 AVC420。
    yuv420: bool,
}

impl CountingDecoder {
    pub fn new(inner: Box<dyn H264Decoder>, stats: Arc<DecodeStats>, yuv420: bool) -> Self {
        stats.decoders_created.fetch_add(1, Ordering::Relaxed);
        Self { inner, stats, yuv420 }
    }

    fn timed<T>(
        &mut self,
        bytes: usize,
        decode: impl FnOnce(&mut dyn H264Decoder) -> DecoderResult<T>,
    ) -> DecoderResult<T> {
        let started = Instant::now();
        let result = decode(self.inner.as_mut());
        let micros = u64::try_from(started.elapsed().as_micros()).unwrap_or(u64::MAX);
        self.stats.pictures.fetch_add(1, Ordering::Relaxed);
        self.stats.bytes.fetch_add(bytes as u64, Ordering::Relaxed);
        self.stats.total_micros.fetch_add(micros, Ordering::Relaxed);
        self.stats.max_micros.fetch_max(micros, Ordering::Relaxed);
        if result.is_err() {
            self.stats.errors.fetch_add(1, Ordering::Relaxed);
        }
        result
    }
}

// 每个方法都原样转给里面的解码器：少转一个，图形管线就会按默认实现走另一条路，量出来的就不是实际路径了。
impl H264Decoder for CountingDecoder {
    fn decode(&mut self, data: &[u8]) -> DecoderResult<DecodedFrame> {
        self.timed(data.len(), |inner| inner.decode(data))
    }

    fn submit(&mut self, data: &[u8]) -> DecoderResult<DecodeStatus> {
        self.timed(data.len(), |inner| inner.submit(data))
    }

    fn poll_decoded(&mut self) -> Option<DecoderResult<DecodedPicture>> {
        self.inner.poll_decoded()
    }

    fn flush(&mut self) {
        self.inner.flush();
    }

    fn decode_yuv420(&mut self, data: &[u8]) -> DecoderResult<Yuv420Frame> {
        self.timed(data.len(), |inner| inner.decode_yuv420(data))
    }

    fn decode_yuv420_into(&mut self, data: &[u8], out: &mut Yuv420Frame) -> DecoderResult<()> {
        self.timed(data.len(), |inner| inner.decode_yuv420_into(data, out))
    }

    fn supports_yuv420(&self) -> bool {
        self.yuv420 && self.inner.supports_yuv420()
    }

    fn submit_returns_yuv420(&self) -> bool {
        self.yuv420 && self.inner.submit_returns_yuv420()
    }

    fn wait_until_ready(&mut self) -> bool {
        self.inner.wait_until_ready()
    }

    fn reset(&mut self) {
        self.inner.reset();
    }

    fn discard_pending(&mut self) {
        self.inner.discard_pending();
    }
}
