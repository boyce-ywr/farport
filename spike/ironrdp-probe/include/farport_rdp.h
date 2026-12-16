// Farport RDP 核心的 C 接口（探针级，见 src/cabi.rs）。
#ifndef FARPORT_RDP_H
#define FARPORT_RDP_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define FARPORT_RDP_ABI_VERSION 1u

#define FARPORT_RDP_STATE_CONNECTED 1u
#define FARPORT_RDP_STATE_FAILED 2u
#define FARPORT_RDP_STATE_CLOSED 3u

typedef struct FarportRdpSession FarportRdpSession;

// 所有回调都在会话线程上调用；回调返回后指针失效。
typedef struct FarportRdpCallbacks {
    void *context;
    void (*on_state)(void *context, uint32_t state, const char *detail);
    bool (*on_certificate)(void *context, const uint8_t *der, size_t der_len, const char *sha256_hex);
    // pixels：width * height 个 0x00RRGGBB，紧密排列。
    void (*on_frame)(void *context, uint16_t framebuffer_width, uint16_t framebuffer_height,
                     uint16_t x, uint16_t y, uint16_t width, uint16_t height, const uint32_t *pixels);
} FarportRdpCallbacks;

uint32_t farport_rdp_abi_version(void);

// domain 可为 NULL。失败返回 NULL。
FarportRdpSession *farport_rdp_connect(const char *host, uint16_t port, const char *username, const char *domain,
                                       const char *password, uint16_t width, uint16_t height,
                                       FarportRdpCallbacks callbacks);
bool farport_rdp_send_scancode(FarportRdpSession *session, uint8_t code, bool extended, bool pressed);
// 等会话线程结束后返回。不能在回调里调用。
void farport_rdp_close(FarportRdpSession *session);

// ---- 以下只在带 test-target 特性的静态库里有 ----

typedef struct FarportRdpTestTarget FarportRdpTestTarget;

FarportRdpTestTarget *farport_rdp_test_target_start(void);
uint16_t farport_rdp_test_target_port(const FarportRdpTestTarget *target);
const char *farport_rdp_test_target_username(void);
const char *farport_rdp_test_target_password(void);
const char *farport_rdp_test_target_domain(void);
bool farport_rdp_test_target_fill(const FarportRdpTestTarget *target, uint16_t x, uint16_t y, uint16_t width,
                                  uint16_t height, uint8_t red, uint8_t green, uint8_t blue);
// 扫描码 | 0x100（按下）| 0x200（E0 前缀）；超时返回 -1。
int32_t farport_rdp_test_target_next_key(const FarportRdpTestTarget *target, uint32_t timeout_ms);
void farport_rdp_test_target_free(FarportRdpTestTarget *target);

#endif
