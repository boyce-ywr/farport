// 头文件与静态库对不对得上：布局用 _Static_assert 核对（数字与 src/cabi.rs 里的一致），
// 再真的走一遍——连一个没人监听的端口，应收到 connecting、failed 两次状态回调，JSON 里是 unreachable。
#include "farport_rdp.h"

#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

_Static_assert(sizeof(void *) == 8, "64-bit only");
_Static_assert(sizeof(FarportRdpConfig) == 72, "FarportRdpConfig");
_Static_assert(sizeof(FarportRdpRect) == 8, "FarportRdpRect");
_Static_assert(sizeof(FarportRdpStatus) == 32, "FarportRdpStatus");
_Static_assert(sizeof(FarportRdpCallbacks) == 48, "FarportRdpCallbacks");
_Static_assert(offsetof(FarportRdpConfig, nla) == 48, "FarportRdpConfig.nla");
_Static_assert(offsetof(FarportRdpConfig, tunnel_argv) == 64, "FarportRdpConfig.tunnel_argv");
_Static_assert(offsetof(FarportRdpStatus, link_kbps) == 16, "FarportRdpStatus.link_kbps");

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static uint32_t states[8];
static int state_count;
static char last_json[2048];

static void on_state(void *context, uint32_t state, const char *json) {
    pthread_mutex_lock(&lock);
    if (context != (void *)&state_count) { fprintf(stderr, "FAIL · context 没有原样传回\n"); exit(1); }
    if (state_count < 8) states[state_count++] = state;
    snprintf(last_json, sizeof last_json, "%s", json);
    pthread_mutex_unlock(&lock);
}
static void on_frame(void *c, uint32_t s, bool f, uint16_t w, uint16_t h, const uint32_t *p, const FarportRdpRect *r, size_t n) { (void)c; (void)s; (void)f; (void)w; (void)h; (void)p; (void)r; (void)n; }
static void on_pointer(void *c, uint32_t k, uint16_t w, uint16_t h, uint16_t x, uint16_t y, const uint8_t *p) { (void)c; (void)k; (void)w; (void)h; (void)x; (void)y; (void)p; }
static void on_status(void *c, const FarportRdpStatus *s) { (void)c; (void)s; }
static void on_rollback(void *c, uint16_t w, uint16_t h) { (void)c; (void)w; (void)h; }

int main(int argc, char **argv) {
    if (argc != 2) { fprintf(stderr, "usage: smoke <closed-port>\n"); return 2; }
    if (farport_rdp_abi_version() != FARPORT_RDP_ABI_VERSION) { fprintf(stderr, "FAIL · 头文件与静态库的 ABI 版本不一致\n"); return 1; }
    FarportRdpCallbacks callbacks = {&state_count, on_state, on_frame, on_pointer, on_status, on_rollback};
    if (farport_rdp_start(NULL, callbacks) != NULL) { fprintf(stderr, "FAIL · 空配置应返回 NULL\n"); return 1; }

    FarportRdpConfig config = {0};
    config.address = "127.0.0.1";
    config.port = (uint16_t)atoi(argv[1]);
    config.username = "alice";
    config.password = "not-used";
    config.width = 1024;
    config.height = 768;
    config.scale_percent = 100;
    config.nla = true;
    FarportRdpSession *session = farport_rdp_start(&config, callbacks);
    if (session == NULL) { fprintf(stderr, "FAIL · start 返回 NULL\n"); return 1; }
    if (farport_rdp_send_key(session, 0x1e, false, true)) { fprintf(stderr, "FAIL · 没连上时输入应返回 false\n"); return 1; }
    for (int i = 0; i < 300; i++) {
        pthread_mutex_lock(&lock);
        int done = state_count >= 2;
        pthread_mutex_unlock(&lock);
        if (done) break;
        usleep(50000);
    }
    char *log = farport_rdp_lifecycle_json(session);
    int logged = log != NULL && strstr(log, "\"phase\":\"connect\"") != NULL;
    farport_rdp_string_free(log);
    farport_rdp_close(session);
    if (state_count != 2 || states[0] != FARPORT_RDP_STATE_CONNECTING || states[1] != FARPORT_RDP_STATE_FAILED) { fprintf(stderr, "FAIL · 状态序列不对（%d 个）：%s\n", state_count, last_json); return 1; }
    if (strstr(last_json, "\"kind\":\"unreachable\"") == NULL || strstr(last_json, "\"message\":") == NULL) { fprintf(stderr, "FAIL · 状态 JSON 不对：%s\n", last_json); return 1; }
    if (!logged) { fprintf(stderr, "FAIL · 连接记录里没有 connect\n"); return 1; }
    printf("PASS · C 程序经头文件链接静态库：ABI 版本 %u，结构体布局一致，回调与状态 JSON 正常\n", farport_rdp_abi_version());
    return 0;
}
