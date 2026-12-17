// Dedicated external input controller. Only explicitly selected USB/BT event
// nodes are grabbed. No global keyboard event stream or persistent raw logging.
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <poll.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

#define BITS(n) (((n) + 8) / 8)
#define HAS(a,b) ((a)[(b)/8] & (1u << ((b)%8)))

static uint64_t hash_bytes(uint64_t h, const void *data, size_t n) {
    const unsigned char *p = data;
    while (n--) { h ^= *p++; h *= UINT64_C(1099511628211); }
    return h;
}
static int identify(int fd, char id[17], char name[256]) {
    struct input_id dev = {0};
    unsigned char keys[BITS(KEY_MAX)] = {0}, abs[BITS(ABS_MAX)] = {0};
    char unique[256] = {0}, phys[256] = {0};
    if (ioctl(fd, EVIOCGID, &dev) < 0 ||
        (dev.bustype != BUS_USB && dev.bustype != BUS_BLUETOOTH) ||
        ioctl(fd, EVIOCGBIT(EV_KEY, sizeof(keys)), keys) < 0 ||
        ioctl(fd, EVIOCGNAME(255), name) < 0) return 0;
    ioctl(fd, EVIOCGBIT(EV_ABS, sizeof(abs)), abs);
    // Never grab touchscreens, digitizers, mice or system buttons.
    if (HAS(keys, BTN_TOUCH) || HAS(keys, BTN_MOUSE) || HAS(abs, ABS_MT_POSITION_X)) return 0;
    int usable = 0;
    for (int i = KEY_ESC; i <= KEY_MAX; ++i)
        if (HAS(keys, i) && (i <= KEY_MICMUTE || (i >= BTN_JOYSTICK && i <= BTN_THUMBR))) { usable = 1; break; }
    if (!usable && !HAS(abs, ABS_HAT0X) && !HAS(abs, ABS_HAT0Y)) return 0;
    ioctl(fd, EVIOCGUNIQ(255), unique);
    ioctl(fd, EVIOCGPHYS(255), phys);
    uint64_t h = hash_bytes(UINT64_C(14695981039346656037), &dev, sizeof(dev));
    h = hash_bytes(h, name, strlen(name) + 1);
    const char *identity = unique[0] ? unique : phys;
    h = hash_bytes(h, identity, strlen(identity));
    snprintf(id, 17, "%016llx", (unsigned long long)h);
    for (char *p = name; *p; ++p) if ((unsigned char)*p < 32 || *p == 127) *p = ' ';
    return 1;
}
static int valid_path(const char *path) {
    const char *prefix = "/dev/input/event";
    if (strncmp(path, prefix, strlen(prefix)) != 0) return 0;
    const char *p = path + strlen(prefix);
    return *p && strspn(p, "0123456789") == strlen(p) && strlen(p) <= 5;
}
static int inventory(void) {
    for (int i = 0; i < 256; i++) {
        char path[64], id[17], name[256] = {0};
        snprintf(path, sizeof(path), "/dev/input/event%d", i);
        int fd = open(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
        if (fd < 0) continue;
        if (identify(fd, id, name)) printf("%s\t%s\t%s\n", id, path, name);
        close(fd);
    }
    return 0;
}
static void synchronize(int fd, unsigned char *down, int *hat) {
    memset(down, 0, BITS(KEY_MAX));
    ioctl(fd, EVIOCGKEY(BITS(KEY_MAX)), down);
    for (int i=0; i<8; i++) {
        struct input_absinfo info = {0};
        hat[i] = ioctl(fd, EVIOCGABS(ABS_HAT0X+i), &info) >= 0 ? info.value : 0;
    }
}
static int capture(const char *path, const char *expected) {
    if (!valid_path(path)) return 2;
    int fd = open(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
    char id[17], name[256] = {0};
    if (fd < 0 || !identify(fd, id, name) || strcmp(id, expected)) {
        if (fd >= 0) close(fd);
        return 3;
    }
    if (ioctl(fd, EVIOCGRAB, 1) < 0) { close(fd); return 4; }
    unsigned char down[BITS(KEY_MAX)];
    int hat[8], dropped = 0;
    synchronize(fd, down, hat);
    puts("READY");
    // Closing the parent pipe releases the grab even if the app dies.
    struct pollfd fds[2] = {{fd, POLLIN, 0}, {STDIN_FILENO, POLLIN, 0}};
    for (;;) {
        int n = poll(fds, 2, -1);
        if (n < 0) { if (errno == EINTR) continue; break; }
        if (fds[1].revents || (fds[0].revents & (POLLERR | POLLHUP | POLLNVAL))) break;
        if (!(fds[0].revents & POLLIN)) continue;
        struct input_event ev;
        ssize_t size = read(fd, &ev, sizeof(ev));
        if (size < 0 && (errno == EAGAIN || errno == EINTR)) continue;
        if (size != (ssize_t)sizeof(ev)) break;
        if (ev.type == EV_SYN && ev.code == SYN_DROPPED) { dropped = 1; continue; }
        if (dropped) {
            if (ev.type == EV_SYN && ev.code == SYN_REPORT) { synchronize(fd, down, hat); dropped = 0; }
            continue;
        }
        if (ev.type == EV_KEY && ev.code <= KEY_MAX) {
            if (ev.value == 1 && !HAS(down, ev.code)) {
                down[ev.code/8] |= 1u << (ev.code%8);
                printf("P 1 %u 1\n", ev.code);
            } else if (ev.value == 0) down[ev.code/8] &= ~(1u << (ev.code%8));
        } else if (ev.type == EV_ABS && ev.code >= ABS_HAT0X && ev.code <= ABS_HAT3Y) {
            int *last = &hat[ev.code - ABS_HAT0X];
            if ((ev.value == -1 || ev.value == 1) && *last != ev.value)
                printf("P 3 %u %d\n", ev.code, ev.value);
            *last = ev.value;
        }
    }
    ioctl(fd, EVIOCGRAB, 0);
    close(fd);
    return 0;
}
int main(int argc, char **argv) {
    setvbuf(stdout, NULL, _IOLBF, 0);
    if (argc == 2 && !strcmp(argv[1], "list")) return inventory();
    if (argc == 4 && !strcmp(argv[1], "capture")) return capture(argv[2], argv[3]);
    return 2;
}
