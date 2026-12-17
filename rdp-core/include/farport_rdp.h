// Farport RDP 核心的 C 接口。实现在 rdp-core/src/cabi.rs，两边必须一起改。
//
// 线程约定：farport_rdp_start 立刻返回；所有回调都在会话线程上调用，壳自己切回主线程。
// 回调返回后传入的指针即失效。farport_rdp_close 返回后不再有回调。
#ifndef FARPORT_RDP_H
#define FARPORT_RDP_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// 改了任何结构体或函数签名就加一；壳启动时核对 farport_rdp_abi_version()。
#define FARPORT_RDP_ABI_VERSION 2u

#define FARPORT_RDP_STATE_CONNECTING 1u
#define FARPORT_RDP_STATE_CONNECTED 2u
#define FARPORT_RDP_STATE_RECONNECTING 3u
#define FARPORT_RDP_STATE_FAILED 4u
#define FARPORT_RDP_STATE_CLOSED 5u

#define FARPORT_RDP_POINTER_DEFAULT 0u
#define FARPORT_RDP_POINTER_HIDDEN 1u
#define FARPORT_RDP_POINTER_BITMAP 2u

typedef struct FarportRdpSession FarportRdpSession;

// 字符串都是 UTF-8、以 0 结尾，farport_rdp_start 返回后即可释放。
typedef struct FarportRdpConfig {
    // 桌面目标地址与端口。证书按它记，不按实际拨的地址。
    const char *address;
    uint16_t port;
    const char *username;
    // 可为 NULL 或空串：本地账户。
    const char *domain;
    const char *password;
    uint16_t width;
    uint16_t height;
    // 桌面缩放百分比，100–500。
    uint32_t scale_percent;
    bool nla;
    // 用户确认过的证书指纹（SHA-256 十六进制）；没有时为 NULL。
    const char *pinned_sha256;
    // 经 SSH 通道时的子进程命令行：以 NULL 结尾的字符串数组，第一个是程序。直连时为 NULL。
    const char *const *tunnel_argv;
} FarportRdpConfig;

typedef struct FarportRdpRect {
    uint16_t x;
    uint16_t y;
    uint16_t width;
    uint16_t height;
} FarportRdpRect;

// 每秒一次的统计。拿不到的项为 -1。
typedef struct FarportRdpStatus {
    uint32_t fps;
    uint32_t updates;
    int32_t rtt_ms;
    // 往返时间是不是服务器持续测的（否则只是连接时那一次）。
    bool rtt_live;
    int32_t link_kbps;
    int32_t received_kbps;
    int32_t sent_kbps;
    uint16_t width;
    uint16_t height;
} FarportRdpStatus;

typedef struct FarportRdpCallbacks {
    void *context;
    // json：会话状态，如 {"state":"connected","width":1920,"height":1080,"nla":true,"kerberos":false}。
    // 失败时带 failure.kind / failure.code / failure.detail，另有 message（给用户看的中文提示）、
    // messageTemplate 与 target（要翻译时用）、retryable、asksForCredentials；
    // 证书需要确认时带 certificate.sha256 / subject / issuer / notBefore / notAfter。
    void (*on_state)(void *context, uint32_t state, const char *json);
    // 一帧。framebuffer：framebuffer_width * framebuffer_height 个 0x00RRGGBB（小端机器上按字节看是
    // B、G、R、0，可以整行拷进 BGRA 的 IOSurface）。只有 rects 里的区域变了；full 为真时只有一块，覆盖整帧。
    void (*on_frame)(void *context, uint32_t sequence, bool full, uint16_t framebuffer_width,
                     uint16_t framebuffer_height, const uint32_t *framebuffer, const FarportRdpRect *rects,
                     size_t rect_count);
    // 远端光标。kind 为 FARPORT_RDP_POINTER_BITMAP 时 rgba 是 width * height * 4 字节（未预乘），否则为 NULL。
    void (*on_pointer)(void *context, uint32_t kind, uint16_t width, uint16_t height, uint16_t hotspot_x,
                       uint16_t hotspot_y, const uint8_t *rgba);
    void (*on_status)(void *context, const FarportRdpStatus *status);
    // 改分辨率没成，远端仍是这个尺寸。
    void (*on_resize_rolled_back)(void *context, uint16_t width, uint16_t height);
} FarportRdpCallbacks;

uint32_t farport_rdp_abi_version(void);

// 开始一个会话。参数不合法时返回 NULL。callbacks.context 在 farport_rdp_close 返回前必须有效。
FarportRdpSession *farport_rdp_start(const FarportRdpConfig *config, FarportRdpCallbacks callbacks);

// 输入。没连上时返回 false。坐标是远端桌面的像素坐标。
// 键盘只发扫描码（Set 1），extended 对应 E0 前缀；字符由远端的键盘布局和输入法决定。
bool farport_rdp_send_key(const FarportRdpSession *session, uint8_t code, bool extended, bool pressed);
bool farport_rdp_send_unicode(const FarportRdpSession *session, uint32_t scalar, bool pressed);
bool farport_rdp_send_mouse_move(const FarportRdpSession *session, uint16_t x, uint16_t y);
// button：0 左、1 中、2 右、3 后退、4 前进。
bool farport_rdp_send_mouse_button(const FarportRdpSession *session, uint32_t button, bool pressed);
// delta 以 120 为一格，正数向上或向右。
bool farport_rdp_send_wheel(const FarportRdpSession *session, bool horizontal, int16_t delta);
// 松开所有还按着的键和鼠标键。桌面失去焦点时调用。
bool farport_rdp_release_all(const FarportRdpSession *session);

// 窗口尺寸变了。核心做防抖；没成会经 on_resize_rolled_back 报告。
void farport_rdp_resize(const FarportRdpSession *session, uint16_t width, uint16_t height, uint32_t scale_percent);
// 后台时暂停出帧；恢复时先来一次整帧。
void farport_rdp_set_paused(const FarportRdpSession *session, bool paused);
// 要求重发一次整帧和当前光标。
void farport_rdp_refresh(const FarportRdpSession *session);
// 正在等重连时立刻重连。
void farport_rdp_reconnect_now(const FarportRdpSession *session);

// 连接记录（JSON 数组，每项 atMs、phase、detail）。用 farport_rdp_string_free 释放。
char *farport_rdp_lifecycle_json(const FarportRdpSession *session);
void farport_rdp_string_free(char *text);

// 断开并释放。等会话线程结束后返回；之后不再有回调，回环端口已关闭。不能在回调里调用。
void farport_rdp_close(FarportRdpSession *session);

#ifdef __cplusplus
}
#endif

#endif
