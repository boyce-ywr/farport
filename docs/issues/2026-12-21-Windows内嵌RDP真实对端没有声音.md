# Windows 内嵌 RDP：真实对端不发声音

2026-12-20 [第 3 期实测](2026-12-20-Windows内嵌RDP系统快捷键与实机补测.md)发现，2026-12-21 定位并修复，提交 `30f8e24`。影响 Windows 0.1.12 内嵌桌面的“在本机播放”（P0）。系统客户端不走这条路径。

**客户端少报了 `rdpdr` 静态通道。** 在 sh-win（Windows Server 2025 Datacenter，build 26100）上，只报 `rdpsnd` 能拿到通道号，但服务端不建音频动态通道，连格式列表都不发。补上不带任何设备的 `rdpdr`，同一会话、同一段测试音就能收到并播放。**出声已验证，音画同步未通过。**

## 先分清通道有没有分配、服务端有没有发数据

用临时 IronRDP 探针经 SSH 转发连接同一普通用户，保留静态 `rdpsnd`、两个声音动态通道监听器、本机播放标志和相同 PCM 列表，只切换是否声明空 `rdpdr`。登录后在该会话运行 `SoundPlayer.PlaySync()`，两轮任务退出码均为 0。只记录 GCC 通道名和编号、跳过加入标志、动态通道创建与声音事件，不输出连接凭据。

| 观察点 | 不带 `rdpdr` | 带空 `rdpdr` |
| --- | --- | --- |
| GCC 返回的静态通道号（本次连接） | `drdynvc` 1004、`rdpsnd` 1005 | 前两项一样，另有 `rdpdr` 1006 |
| MCS 加入 | `SKIP_CHANNELJOIN_SUPPORTED`，无逐个 Join | 同左 |
| 音频动态通道 | 无创建请求，其他 DVC 正常 | 建立 `AUDIO_PLAYBACK_DVC` 和 `AUDIO_PLAYBACK_LOSSY_DVC` |
| 首个声音 PDU | 无，0 格式、0 包 | 播放时收到 `ServerAudioFormatPdu` V8（30 种格式），随后 `Training`、`Wave2` |
| 音频内容 | 0 字节 | 44.1 kHz、双声道、16 位 PCM，65 × 32,768 = 2,129,920 字节，峰值 12,001 |

因此不是 `rdpsnd` 没拿到编号，也不是客户端挑错协议版本或格式；故障发生在挑格式之前。未播放时，即使动态通道已经建好，探针也可能收不到格式 PDU。PCM 探针波形块平均间隔 185.8 ms，最大 256.7 ms；这是到包间隔，不是播放延迟。

**模拟对端的边界：** 当前 `examples/rdp-target.rs` 调 `src/target.rs`，没有挂声音工厂。复跑能分配 `rdpsnd` 1005，但没有声音格式和样本。二期另一次模拟验收记下的 48 kHz 静音协商，既不能代表当前示例会发声音，也不能证明 Windows 会发包。新增 Windows 壳测试只用模拟端验证设置传入和连接成功。

## 修法和回归

`rdp-core/Cargo.toml` 仅 Windows 启用 IronRDP 的 `client-rdpdr`。`src/ironrdp_engine.rs` 只在 `Audio::Local` 时打开它，不提供设备工厂，使用上游 `NoopRdpdrBackend`。驱动器列表为空，显式关闭串并口和打印机，不启用智能卡或麦克风。`Remote` 和 `Off` 不开这两个输出相关通道。沿用原有静态及动态声音通道共用的 CPAL 后端和 40–300 ms 缓冲设置，不加第二个播放器。

- Windows `rdp-core`：`cargo test --locked --offline --lib` 43 项通过，覆盖三种模式、空设备与延迟设置。`windows/src-tauri`：`cargo test --locked --lib` 报告 25 项通过，新增逐主机 `local` 覆盖全局 `off`、传入 160 ms 并连接模拟端；已有凭据库用例在 SSH 环境有提前返回分支，不据此认定凭据库已验。`npm test` 20 项、`npm run build` 通过。
- Mac：`scripts/check-rdp-core.sh` 69 项、双架构静态库、C ABI v2 冒烟通过；`scripts/check.sh` 3,430 项核心断言通过。

## Windows 原生播放和时间差

在同一台 sh-win 上运行 Windows 客户端，回环连真实 RDP 服务。远端一次播放 12 秒的 WAV，每秒前 300 ms 为 1 kHz 正弦，每秒同时把窗口从黑变白。客户端不限制格式，原生后端实际选中 44.1 kHz 双声道 AAC，Media Foundation 解码后经 CPAL/WASAPI 输出。从已有的 VB-Cable 录音端采样，**不是把探针存下来的 PCM 当作播放结果**。

临时测试分别记录核心收到中心像素变白的时刻、Windows 壳 `Desktops::open` 发出二进制帧包后测试接收端读到白色的时刻。用同机时钟、录音 20 ms 块的采集时间戳和块内脉冲起点估算偏差。每轮 12 次有效脉冲，取连续约 300 ms 的 1 kHz 波段；一次 100 ms 轮次在首个完整脉冲前还有约 10 ms 短峰，未计作测试音。

| 画面观测点 | 设置缓冲 | 声音比画面晚（估计） |
| --- | ---: | ---: |
| 核心区域更新 | 40 ms | 315–332 ms |
| 核心区域更新，两轮 | 100 ms | 380–436 ms |
| 核心区域更新 | 300 ms | 573–583 ms |
| Windows 壳帧包，默认设置 | 100 ms | 396–439 ms |

壳入口录音峰值 12,089，12 段各取 100 ms 均有 100 个正向过零点。缓冲调节有效，但数值不是端到端延迟。偏差包含远端播放启动、编码、音频设备和虚拟线录音开销，时间戳也有约一块的误差；没量到 WebView 实际上屏或物理扬声器，不能把这约 0.4 秒全归给客户端缓冲。真实视频口型、物理机听感、跨机网络下的同步尚未验证。

## 再遇到无声时

1. 先看“在本机播放”是否被主机设置覆盖。查服务端 `Get-Service AudioSrv,AudioEndpointBuilder` 和音频播放重定向策略（`fDisableCam`），在被连会话里确认输出端点并实际播放。sh-win 两项服务运行中，策略项未配置，`RDP-Tcp` 下 `fDisableCam=0`，已有 VB-Audio 设备正常；未更改策略或安装驱动。只看到“远程音频”不算验收。
2. 核对 GCC 通道分配及是否跳过 Join，再查播放时有没有动态通道和第一个格式 PDU。能收到波形却听不到，再查本机所选格式、解码、WASAPI 打开和录音端是否有信号。不要开全量连接日志。
3. 这次用临时普通账户，测后注销并核对账户、组成员、用户目录、ProfileList、计划任务、临时构建目录和转发均已清除。未登录或注销管理员桌面。
