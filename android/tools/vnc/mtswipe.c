// 在 redroid 里用 uinput 造一块多点触摸屏，打 N 次两指 / 单指滑动（scroll-bench.sh 用；adb input 打不出多指）。
// 事件走真实的内核 → InputReader → App 链路，MotionEvent 的时间戳就是 write 的时刻。
// 用法: mtswipe <手指数> <次数> <x> <起点> <位移> <时长ms> <间隔ms> [x]
//   第 8 个参数为 x 时沿竖屏 x 轴滑（横屏 App 里就是上下滑）；奇偶次方向相反，滑完画面回到原处。
//       mtswipe pinch <cx> <cy> <起始半距> <结束半距> <时长ms>   两指沿竖屏 y 轴张开 / 捏合（放大 / 缩小）
// 编译: gcc -static -O2 -o mtswipe mtswipe.c；在容器里以 root 跑（要写 /dev/uinput、mknod）。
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
static int fd;
static void emit(int type, int code, int val) {
    struct input_event ie; memset(&ie, 0, sizeof ie);
    ie.type = type; ie.code = code; ie.value = val;
    if (write(fd, &ie, sizeof ie) < 0) { perror("write"); exit(1); }
}
static void sleep_ms(long ms) { struct timespec t = { ms / 1000, (ms % 1000) * 1000000L }; nanosleep(&t, 0); }
static long now_us(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec * 1000000L + t.tv_nsec / 1000; }
int main(int argc, char **argv) {
    int pinch = argc == 7 && !strcmp(argv[1], "pinch");
    if (argc < 8 && !pinch) { fprintf(stderr, "usage\n"); return 2; }
    int fingers = pinch ? 2 : atoi(argv[1]), count = pinch ? 1 : atoi(argv[2]);
    int x = atoi(argv[pinch ? 2 : 3]), y0 = atoi(argv[pinch ? 3 : 4]), dy = atoi(argv[5]);
    int dur = atoi(argv[6]), gap = pinch ? 0 : atoi(argv[7]);
    int d0 = pinch ? atoi(argv[4]) : 0;
    int axisx = !pinch && argc > 8 && argv[8][0] == 'x';
    int W = 1080, H = 2400;
    fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) { perror("uinput"); return 1; }
    ioctl(fd, UI_SET_EVBIT, EV_KEY); ioctl(fd, UI_SET_KEYBIT, BTN_TOUCH);
    ioctl(fd, UI_SET_EVBIT, EV_ABS);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_SLOT); ioctl(fd, UI_SET_ABSBIT, ABS_MT_TRACKING_ID);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_POSITION_X); ioctl(fd, UI_SET_ABSBIT, ABS_MT_POSITION_Y);
    ioctl(fd, UI_SET_PROPBIT, INPUT_PROP_DIRECT);
    struct uinput_abs_setup a; memset(&a, 0, sizeof a);
    a.code = ABS_MT_SLOT; a.absinfo.maximum = 9; ioctl(fd, UI_ABS_SETUP, &a);
    a.code = ABS_MT_TRACKING_ID; a.absinfo.maximum = 65535; ioctl(fd, UI_ABS_SETUP, &a);
    a.code = ABS_MT_POSITION_X; a.absinfo.maximum = W - 1; ioctl(fd, UI_ABS_SETUP, &a);
    a.code = ABS_MT_POSITION_Y; a.absinfo.maximum = H - 1; ioctl(fd, UI_ABS_SETUP, &a);
    struct uinput_setup us; memset(&us, 0, sizeof us);
    us.id.bustype = BUS_VIRTUAL; us.id.vendor = 0x1234; us.id.product = 0x5678;
    strcpy(us.name, "farport-bench-touch");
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
    fprintf(stderr, "dev %s node %s\n", sys, node);
    sleep_ms(2500);
    int steps = dur / 8; if (steps < 1) steps = 1;
    int tid = 100;
    for (int c = 0; c < count; c++) {
        int dir = (c % 2 == 0) ? 1 : -1;
        int start = dir > 0 ? y0 : y0 + dy;
        printf("swipe %d start_us %ld\n", c, now_us()); fflush(stdout);
        for (int s = 0; s <= steps; s++) {
            int p = start + dir * dy * s / steps;
            int half = d0 + (dy - d0) * s / steps; /* pinch：当前半距 */
            for (int f = 0; f < fingers; f++) {
                emit(EV_ABS, ABS_MT_SLOT, f);
                if (s == 0) emit(EV_ABS, ABS_MT_TRACKING_ID, tid++);
                if (pinch) {
                    emit(EV_ABS, ABS_MT_POSITION_X, x);
                    emit(EV_ABS, ABS_MT_POSITION_Y, y0 + (f ? half : -half));
                    continue;
                }
                int fx = x + f * 220;
                emit(EV_ABS, ABS_MT_POSITION_X, axisx ? p : fx);
                emit(EV_ABS, ABS_MT_POSITION_Y, axisx ? fx : p);
            }
            if (s == 0) emit(EV_KEY, BTN_TOUCH, 1);
            emit(EV_SYN, SYN_REPORT, 0);
            sleep_ms(8);
        }
        for (int f = 0; f < fingers; f++) { emit(EV_ABS, ABS_MT_SLOT, f); emit(EV_ABS, ABS_MT_TRACKING_ID, -1); }
        emit(EV_KEY, BTN_TOUCH, 0); emit(EV_SYN, SYN_REPORT, 0);
        sleep_ms(gap);
    }
    sleep_ms(300);
    ioctl(fd, UI_DEV_DESTROY); close(fd);
    if (ev >= 0) unlink(node);
    return 0;
}
