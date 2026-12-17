# M5 待办与未验证清单（v1.0.0 收口时整理）

v1.0.0 计划内的功能全部进 master。下面这些**不是没做，是缺条件验证或有已知限制**，逐条列出，谁拿到条件就照着清单验收。

## 一、必须真机（模拟器无法测）
1. 按键到屏幕的真实延迟（redroid 只有 15 Hz，此前 36 ms 的中位数是模拟器下限）
2. 1080p60 稳定性与真实掉帧率
3. 多点手势（现只有单指/双指滚动手工验过）
4. 外接物理键鼠（含 Win/Cmd 键、中键、滚轮）
5. arm64 的 `libwaypoint-rdp.so` 加载与性能（[已验正式包与 5586 ABI 不符](rdp-windows.md)，x86 对照包可建网；仍需真正 arm64 或有可用原生转译的设备）
6. Wi-Fi ↔ 蜂窝切换时的会话恢复
7. TalkBack 实机走查（目前只用 uiautomator 核对过标签）

## 二、必须有真实 Windows 主机
1. **RDP 输入延迟**：FreeRDP shadow 的 p50 47 ms / p90 69 ms 不是 Windows 数据。[真 Windows 验收](rdp-windows.md)未登录，n=0；仍须在已确认 RDPGFX 的 Windows 会话中复测 60 ms 红线。
2. 真实 Windows 的 NLA 协商、证书已核实；最新一次现场认证被服务器拒绝（4625 / `0xc000006a`）。成功登录、剪贴板双向、键鼠注入、服务端触发的 DesktopResize 仍待验（[两端证据与复测方法](rdp-windows.md)）。
3. RDP 多显示器切换（当前只做了 VNC）

## 三、协议侧未覆盖
1. VeNCrypt、Tight 安全类型对真实服务端（目前只有 macOS ARD 与 TigerVNC 验过）
2. macOS：VNC 密码(type 2)、中文输入法下的 Option+字母、Retina、多显示器、登录窗
3. 高动态场景（视频/滚动）下的 VNC 帧率与带宽自适应表现

## 四、功能空缺（排期做）
1. RDP native 侧：多显示器、限速、后台 suppress output（要改 JNI 层）
2. 音视频重定向、驱动器映射（对标 UU 远程的「跨设备文件/声音」）
3. 加密 PPK v3 导入（现在明确报错不支持）
4. 代理不支持用户名/密码认证
5. WoL：真实网卡被唤醒、跨路由器子网定向广播未验

## 五、发布相关
1. 签名 keystore：`keystore/release.jks`（gitignored），口令在 `keystore/password.txt`，另有副本在 `~/android-signing/waypoint/`
2. 建议为每个版本在 GitHub Releases 上传 APK 与变更说明（当前只是本地出包）
