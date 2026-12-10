// 在 redroid 里用 uinput 造一块多点触摸屏，按标准输入里的脚本一步一步打手势（adb input 打不出多指）。
// 和 tools/vnc/mtswipe.c 同一套造设备的办法；区别是手指可以停在屏幕上等截图，每条命令做完回一行 ok。
// 脚本（坐标是竖屏像素）：
//   down <指> <x> <y>                         落下一根手指（指 = 0..9）
//   move <毫秒> <指> <x> <y> [<指> <x> <y>…]   这些手指在这段时间里匀速走到新位置（每 8 ms 一帧）
//   up <指>                                   抬起
//   sleep <毫秒>
// 读到文件尾就销毁设备退出。销毁会触发一次 CONFIG_TOUCHSCREEN 配置变化（Activity 重建），截图要在这之前截。
// 编译: gcc -static -O2 -o mtscript mtscript.c；在容器里以 root 跑（要写 /dev/uinput、mknod）。
#include <linux/uinput.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <time.h>
#include <sys/stat.h>
#include <sys/sysmacros.h>
#include <dirent.h>
#define MAXF 10
static int fd, tid = 100, px[MAXF], py[MAXF], held[MAXF];
static void emit(int type, int code, int val) {
    struct input_event ie; memset(&ie, 0, sizeof ie);
    ie.type = type; ie.code = code; ie.value = val;
    if (write(fd, &ie, sizeof ie) < 0) { perror("write"); exit(1); }
}
static void sleep_ms(long ms) { struct timespec t = { ms / 1000, (ms % 1000) * 1000000L }; nanosleep(&t, 0); }
static int count(void) { int n = 0; for (int i = 0; i < MAXF; i++) n += held[i]; return n; }
static void pos(int f, int x, int y) {
    emit(EV_ABS, ABS_MT_SLOT, f); emit(EV_ABS, ABS_MT_POSITION_X, x); emit(EV_ABS, ABS_MT_POSITION_Y, y);
    px[f] = x; py[f] = y;
}
int main(void) {
    int W = 1080, H = 2400;
    fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) { perror("uinput"); return 1; }
    ioctl(fd, UI_SET_EVBIT, EV_KEY); ioctl(fd, UI_SET_KEYBIT, BTN_TOUCH);
    ioctl(fd, UI_SET_EVBIT, EV_ABS);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_SLOT); ioctl(fd, UI_SET_ABSBIT, ABS_MT_TRACKING_ID);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_POSITION_X); ioctl(fd, UI_SET_ABSBIT, ABS_MT_POSITION_Y);
    ioctl(fd, UI_SET_PROPBIT, INPUT_PROP_DIRECT);
    struct uinput_abs_setup a; memset(&a, 0, sizeof a);
    a.code = ABS_MT_SLOT; a.absinfo.maximum = MAXF - 1; ioctl(fd, UI_ABS_SETUP, &a);
    a.code = ABS_MT_TRACKING_ID; a.absinfo.maximum = 65535; ioctl(fd, UI_ABS_SETUP, &a);
    a.code = ABS_MT_POSITION_X; a.absinfo.maximum = W - 1; ioctl(fd, UI_ABS_SETUP, &a);
    a.code = ABS_MT_POSITION_Y; a.absinfo.maximum = H - 1; ioctl(fd, UI_ABS_SETUP, &a);
    struct uinput_setup us; memset(&us, 0, sizeof us);
    us.id.bustype = BUS_VIRTUAL; us.id.vendor = 0x1234; us.id.product = 0x5679;
    strcpy(us.name, "farport-script-touch");
    ioctl(fd, UI_DEV_SETUP, &us); ioctl(fd, UI_DEV_CREATE);
    char sys[64]; memset(sys, 0, sizeof sys);
    ioctl(fd, UI_GET_SYSNAME(sizeof sys), sys);
    // 容器的 /dev 不跟内核同步：自己 mknod 一个 event 节点，EventHub 靠 inotify 发现
    char path[256]; snprintf(path, sizeof path, "/sys/devices/virtual/input/%s", sys);
    DIR *d = opendir(path); struct dirent *e; int ev = -1;
    while (d && (e = readdir(d))) if (!strncmp(e->d_name, "event", 5)) ev = atoi(e->d_name + 5);
    if (d) closedir(d);
    char node[64]; snprintf(node, sizeof node, "/dev/input/event%d", ev);
    if (ev >= 0) { mkdir("/dev/input", 0755); unlink(node); mknod(node, S_IFCHR | 0660, makedev(13, 64 + ev)); if (chown(node, 0, 1004) != 0) perror("chown"); chmod(node, 0660); }
    sleep_ms(2500);
    printf("ready %s\n", node); fflush(stdout);
    char line[512];
    while (fgets(line, sizeof line, stdin)) {
        char cmd[16]; int n = 0;
        if (sscanf(line, "%15s%n", cmd, &n) != 1) continue;
        char *p = line + n;
        if (!strcmp(cmd, "sleep")) {
            sleep_ms(atol(p));
        } else if (!strcmp(cmd, "down")) {
            int f, x, y;
            if (sscanf(p, "%d %d %d", &f, &x, &y) != 3 || f < 0 || f >= MAXF) { printf("bad\n"); fflush(stdout); continue; }
            emit(EV_ABS, ABS_MT_SLOT, f); emit(EV_ABS, ABS_MT_TRACKING_ID, tid++);
            pos(f, x, y);
            if (count() == 0) emit(EV_KEY, BTN_TOUCH, 1);
            held[f] = 1;
            emit(EV_SYN, SYN_REPORT, 0);
        } else if (!strcmp(cmd, "up")) {
            int f = atoi(p);
            if (f < 0 || f >= MAXF || !held[f]) { printf("bad\n"); fflush(stdout); continue; }
            emit(EV_ABS, ABS_MT_SLOT, f); emit(EV_ABS, ABS_MT_TRACKING_ID, -1);
            held[f] = 0;
            if (count() == 0) emit(EV_KEY, BTN_TOUCH, 0);
            emit(EV_SYN, SYN_REPORT, 0);
        } else if (!strcmp(cmd, "move")) {
            int dur = 0, used = 0, m = 0, f[MAXF], x0[MAXF], y0[MAXF], x1[MAXF], y1[MAXF];
            sscanf(p, "%d%n", &dur, &used); p += used;
            while (m < MAXF && sscanf(p, "%d %d %d%n", &f[m], &x1[m], &y1[m], &used) == 3) {
                p += used;
                if (f[m] < 0 || f[m] >= MAXF || !held[f[m]]) break;
                x0[m] = px[f[m]]; y0[m] = py[f[m]]; m++;
            }
            int steps = dur / 8; if (steps < 1) steps = 1;
            for (int s = 1; s <= steps; s++) {
                for (int i = 0; i < m; i++)
                    pos(f[i], x0[i] + (x1[i] - x0[i]) * s / steps, y0[i] + (y1[i] - y0[i]) * s / steps);
                emit(EV_SYN, SYN_REPORT, 0);
                sleep_ms(8);
            }
        } else { printf("bad\n"); fflush(stdout); continue; }
        printf("ok\n"); fflush(stdout);
    }
    for (int i = 0; i < MAXF; i++) if (held[i]) { emit(EV_ABS, ABS_MT_SLOT, i); emit(EV_ABS, ABS_MT_TRACKING_ID, -1); }
    emit(EV_KEY, BTN_TOUCH, 0); emit(EV_SYN, SYN_REPORT, 0);
    sleep_ms(300);
    ioctl(fd, UI_DEV_DESTROY); close(fd);
    if (ev >= 0) unlink(node);
    return 0;
}
