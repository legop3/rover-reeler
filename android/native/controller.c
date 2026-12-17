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
#include <signal.h>
#include <sys/wait.h>
#include <time.h>
#include <ctype.h>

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
static int inventory(unsigned request) {
    for (int i = 0; i < 256; i++) {
        char path[64], id[17], name[256] = {0};
        snprintf(path, sizeof(path), "/dev/input/event%d", i);
        int fd = open(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
        if (fd < 0) continue;
        if (identify(fd, id, name)) printf("D %u %s\t%s\t%s\n", request, id, path, name);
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
// All device grabs and fixed privileged operations live in this single
// process. The private parent pipe is the lifetime boundary, not a socket.
#define MAX_GRABS 4
struct grab {
    int fd;
    unsigned token;
    unsigned char down[BITS(KEY_MAX)];
    int hat[8], dropped;
};
static struct grab grabs[MAX_GRABS];

static void release(struct grab *g, int notify) {
    if (g->fd < 0) return;
    ioctl(g->fd, EVIOCGRAB, 0);
    close(g->fd);
    g->fd = -1;
    if (notify) printf("X %u\n", g->token);
}
static int grab_device(unsigned token, const char *path, const char *expected) {
    if (!valid_path(path) || strlen(expected) != 16 || !token) return 2;
    struct grab *g = NULL;
    for (int i=0; i<MAX_GRABS; i++) {
        if (grabs[i].fd >= 0 && grabs[i].token == token) return 2;
        if (grabs[i].fd < 0 && !g) g = &grabs[i];
    }
    if (!g) return 2;
    int fd = open(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
    char id[17], name[256] = {0};
    if (fd < 0 || !identify(fd, id, name) || strcmp(id, expected)) {
        if (fd >= 0) close(fd);
        return 3;
    }
    if (ioctl(fd, EVIOCGRAB, 1) < 0) { close(fd); return 4; }
    g->fd = fd; g->token = token; g->dropped = 0;
    synchronize(fd, g->down, g->hat);
    return 0;
}
static void input_event(struct grab *g) {
    struct input_event ev;
    ssize_t size = read(g->fd, &ev, sizeof(ev));
    if (size < 0 && (errno == EAGAIN || errno == EINTR)) return;
    if (size != (ssize_t)sizeof(ev)) { release(g, 1); return; }
    if (ev.type == EV_SYN && ev.code == SYN_DROPPED) { g->dropped = 1; return; }
    if (g->dropped) {
        if (ev.type == EV_SYN && ev.code == SYN_REPORT) {
            synchronize(g->fd, g->down, g->hat); g->dropped = 0;
        }
        return;
    }
    if (ev.type == EV_KEY && ev.code > 0 && ev.code <= KEY_MAX) {
        if (ev.value == 1 && !HAS(g->down, ev.code)) {
            g->down[ev.code/8] |= 1u << (ev.code%8);
            printf("P %u 1 %u 1\n", g->token, ev.code);
        } else if (ev.value == 0) g->down[ev.code/8] &= ~(1u << (ev.code%8));
    } else if (ev.type == EV_ABS && ev.code >= ABS_HAT0X && ev.code <= ABS_HAT3Y) {
        int *last = &g->hat[ev.code - ABS_HAT0X];
        if ((ev.value == -1 || ev.value == 1) && *last != ev.value)
            printf("P %u 3 %u %d\n", g->token, ev.code, ev.value);
        *last = ev.value;
    }
}
// Spawn only a fixed operation, never an arbitrary user-supplied shell line.
// Timeout and parent EOF keep device grabs from surviving a dead application.
static int run(char *const argv[]) {
    pid_t pid = fork();
    if (pid < 0) return 1;
    if (pid == 0) {
        int null = open("/dev/null", O_RDWR);
        if (null < 0) _exit(126);
        dup2(null, 0); dup2(null, 1); dup2(null, 2);
        if (null > 2) close(null);
        execv(argv[0], argv);
        _exit(127);
    }
    for (int i=0; i<120; i++) {
        int status = 0;
        pid_t result = waitpid(pid, &status, WNOHANG);
        if (result == pid) return WIFEXITED(status) ? WEXITSTATUS(status) : 1;
        if (result < 0 && errno != EINTR) return 1;
        struct pollfd p = {STDIN_FILENO, POLLHUP, 0};
        if (poll(&p, 1, 50) > 0 && (p.revents & (POLLHUP|POLLERR|POLLNVAL))) break;
    }
    kill(pid, SIGKILL);
    while (waitpid(pid, NULL, 0) < 0 && errno == EINTR) {}
    return 1;
}
static int package_ok(const char *p) {
    size_t n = strlen(p);
    if (!n || n > 200 || !strchr(p, '.')) return 0;
    for (; *p; ++p) if (!isalnum((unsigned char)*p) && *p != '.' && *p != '_') return 0;
    return 1;
}
static void command(char *line) {
    unsigned req=0, token=0;
    char op[32]={0}, a[256]={0}, b[256]={0};
    int fields=sscanf(line, "%u %31s %255s %255s", &req, op, a, b);
    if (fields < 2 || !req) return;
    int result=2;
    if (!strcmp(op,"check") && fields==2) result=geteuid()==0 ? 0 : 1;
    else if (!strcmp(op,"list") && fields==2) result=inventory(req);
    else if (!strcmp(op,"grab") && fields==4 && sscanf(a,"%u",&token)==1) {
        // b is the path; the fifth field is the stable identifier.
        char identity[32]={0};
        if (sscanf(line,"%*u %*s %*s %*s %31s",identity)==1) result=grab_device(token,b,identity);
    } else if (!strcmp(op,"release") && fields==3 && sscanf(a,"%u",&token)==1) {
        for (int i=0;i<MAX_GRABS;i++) if(grabs[i].fd>=0 && grabs[i].token==token) release(&grabs[i],0);
        result=0;
    } else if (!strcmp(op,"screen") && fields==3 && (!strcmp(a,"on")||!strcmp(a,"off"))) {
        char *args[]={"/system/bin/input","keyevent",!strcmp(a,"on")?"224":"223",NULL};
        result=run(args);
    } else if (!strcmp(op,"launch") && fields==3 && package_ok(a)) {
        char *args[]={"/system/bin/am","start","-a","android.intent.action.MAIN","-c","android.intent.category.LAUNCHER","-p",a,NULL};
        result=run(args);
    } else if (!strcmp(op,"key") && fields==3) {
        // A small set of ordinary foreground navigation/media keys.
        const char *keys[]={"4","19","20","21","22","23","62","66","85","86","87","88","126","127",NULL};
        for(int i=0;keys[i];i++) if(!strcmp(a,keys[i])) {
            char *args[]={"/system/bin/input","keyevent",a,NULL}; result=run(args); break;
        }
    } else if (!strcmp(op,"overlay") && fields==2) {
        char *args[]={"/system/bin/cmd","appops","set","land.otter.reeler","SYSTEM_ALERT_WINDOW","allow",NULL};
        result=run(args);
    } else if (!strcmp(op,"accessibility") && fields==2) {
        char *args[]={"/system/bin/sh","-c",
            "old=$(settings get secure enabled_accessibility_services); "
            "case \":$old:\" in *:land.otter.reeler/land.otter.reeler.MediaAccess:*|*:land.otter.reeler/.MediaAccess:*) ;; *) "
            "if [ -z \"$old\" ] || [ \"$old\" = null ]; then old=land.otter.reeler/land.otter.reeler.MediaAccess; "
            "else old=\"$old:land.otter.reeler/land.otter.reeler.MediaAccess\"; fi; "
            "settings put secure enabled_accessibility_services \"$old\" || exit 1;; esac; "
            "settings put secure accessibility_enabled 1",NULL};
        result=run(args);
    }
    printf("R %u %d\n",req,result);
}
static int serve(void) {
    for(int i=0;i<MAX_GRABS;i++) grabs[i].fd=-1;
    char line[1024]; size_t length=0; int overflow=0;
    for (;;) {
        struct pollfd fds[MAX_GRABS+1];
        fds[0]=(struct pollfd){STDIN_FILENO,POLLIN,0};
        for(int i=0;i<MAX_GRABS;i++) fds[i+1]=(struct pollfd){grabs[i].fd,POLLIN,0};
        int n=poll(fds,MAX_GRABS+1,-1);
        if(n<0) { if(errno==EINTR) continue; break; }
        if(fds[0].revents & (POLLHUP|POLLERR|POLLNVAL)) break;
        if(fds[0].revents & POLLIN) {
            char buf[512]; ssize_t count=read(STDIN_FILENO,buf,sizeof(buf));
            if(count<=0) break;
            for(ssize_t j=0;j<count;j++) {
                if(buf[j]=='\n') {
                    if(!overflow) { line[length]=0; command(line); }
                    length=0; overflow=0;
                } else if(length+1<sizeof(line)) line[length++]=buf[j];
                else overflow=1;
            }
        }
        for(int i=0;i<MAX_GRABS;i++) {
            if(grabs[i].fd<0 || fds[i+1].fd!=grabs[i].fd) continue;
            if(fds[i+1].revents & (POLLERR|POLLHUP|POLLNVAL)) release(&grabs[i],1);
            else if(fds[i+1].revents & POLLIN) input_event(&grabs[i]);
        }
    }
    for(int i=0;i<MAX_GRABS;i++) release(&grabs[i],0);
    return 0;
}
int main(int argc, char **argv) {
    setvbuf(stdout,NULL,_IOLBF,0);
    if(argc==2 && !strcmp(argv[1],"list")) return inventory(0);
    if(argc==2 && !strcmp(argv[1],"serve")) return serve();
    return 2;
}
