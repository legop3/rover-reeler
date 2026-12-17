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
#include <sys/stat.h>
#include <unistd.h>
#include <signal.h>
#include <sys/wait.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <stddef.h>
#include <time.h>
#include <ctype.h>
#include <limits.h>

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
// Child output is multiplexed into request rows, never into protocol commands.
// Video chunks are individually base64 encoded on the private broker pipe.
// Standard Android screenrecord respects secure surfaces.
static void emit_binary(char type,unsigned req,const unsigned char *data,size_t n) {
    static const char alphabet[]="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    char out[4097]; size_t j=0;
    for(size_t i=0;i<n;i+=3) {
        unsigned a=data[i], b=i+1<n?data[i+1]:0, c=i+2<n?data[i+2]:0;
        out[j++]=alphabet[a>>2]; out[j++]=alphabet[((a&3)<<4)|(b>>4)];
        out[j++]=i+1<n?alphabet[((b&15)<<2)|(c>>6)]:'=';
        out[j++]=i+2<n?alphabet[c&63]:'=';
    }
    out[j]=0; printf("%c %u %s\n",type,req,out);
}
static int64_t milliseconds(void) {
    struct timespec t;
    if(clock_gettime(CLOCK_MONOTONIC,&t)) return 0;
    return (int64_t)t.tv_sec*1000+t.tv_nsec/1000000;
}
static int video_fd=-1;
static pid_t video_pid=-1;
static unsigned video_token=0;
static void pump_video(void);
static int run_input(unsigned req,char *const argv[],int input_fd,int timeout_ms,int finish_on_disconnect) {
    int pipefd[2];
    if(pipe(pipefd)) return 1;
    fcntl(pipefd[0],F_SETFD,FD_CLOEXEC);
    fcntl(pipefd[1],F_SETFD,FD_CLOEXEC);
    pid_t pid=fork();
    if(pid<0){close(pipefd[0]);close(pipefd[1]);return 1;}
    if(pid==0){
        close(pipefd[0]);
        int null=input_fd>=0?input_fd:open("/dev/null",O_RDWR);
        if(null<0) _exit(126);
        dup2(null,0); dup2(pipefd[1],1); dup2(pipefd[1],2);
        if(null>2) close(null);
        if(pipefd[1]>2) close(pipefd[1]);
        execv(argv[0],argv);
        perror(argv[0]);
        _exit(127);
    }
    close(pipefd[1]);
    int flags=fcntl(pipefd[0],F_GETFL,0);
    if(flags>=0) fcntl(pipefd[0],F_SETFL,flags|O_NONBLOCK);
    int status=0, finished=0, eof=0, failed=0;
    size_t used=0;
    char diagnostic[2049]={0};
    int64_t deadline=milliseconds()+timeout_ms;
    while(!finished||!eof){
        if(milliseconds()>=deadline){failed=1;break;}
        if(!finished){
            pid_t w=waitpid(pid,&status,WNOHANG);
            if(w==pid) finished=1;
            else if(w<0&&errno!=EINTR){failed=1;break;}
        }
        struct pollfd fds[3]={{eof?-1:pipefd[0],POLLIN,0},{finish_on_disconnect?-1:STDIN_FILENO,0,0},{video_fd,POLLIN,0}};
        int n=poll(fds,3,50);
        if(n<0){if(errno==EINTR)continue;failed=1;break;}
        if(fds[1].revents&(POLLHUP|POLLERR|POLLNVAL)){failed=1;break;}
        if(video_fd>=0 && fds[2].revents&(POLLIN|POLLHUP|POLLERR|POLLNVAL)) pump_video();
        if(fds[0].revents&(POLLIN|POLLHUP|POLLERR)){
            unsigned char buffer[3072];
            ssize_t count=read(pipefd[0],buffer,sizeof(buffer));
            if(count==0)eof=1;
            else if(count<0){if(errno!=EINTR&&errno!=EAGAIN){failed=1;break;}}
            else {
                for(ssize_t i=0;i<count&&used<sizeof(diagnostic)-1;i++){
                    unsigned char ch=buffer[i]; diagnostic[used++]=(ch<32||ch==127)?' ':ch;
                }
            }
        }
    }
    close(pipefd[0]);
    if(!finished){kill(pid,SIGKILL);while(waitpid(pid,&status,0)<0&&errno==EINTR){}}
    if(used){diagnostic[used]=0;printf("D %u %s\n",req,diagnostic);}
    if(failed) {
        printf("D %u Android operation timed out or was interrupted\n",req);
        return 1;
    }
    return WIFEXITED(status)?WEXITSTATUS(status):1;
}
static int run(unsigned req,char *const argv[]) {
    return run_input(req,argv,-1,7000,0);
}
static int install_update(unsigned req,const char *user) {
    // Only this package's private staged file and current app user.
    // Never accept an arbitrary package, path, flags or shell expression.
    char path[160],size[32];
    int n=snprintf(path,sizeof(path),"/data/user/%s/land.otter.reeler/files/reeler-update.apk",user);
    if(n<0||(size_t)n>=sizeof(path))return 2;
    int fd=open(path,O_RDONLY|O_CLOEXEC|O_NOFOLLOW);
    if(fd<0){printf("D %u Staged Reeler APK unavailable\n",req);return 1;}
    struct stat st;
    if(fstat(fd,&st)||!S_ISREG(st.st_mode)||st.st_size<=0||st.st_size>200LL*1024*1024||
       (st.st_uid/100000)!=(unsigned)strtoul(user,NULL,10)){
        close(fd);printf("D %u Invalid staged Reeler APK\n",req);return 1;
    }
    snprintf(size,sizeof(size),"%lld",(long long)st.st_size);
    // Streaming avoids package manager SELinux restrictions on private paths.
    // The app verifies the release and signer; Android enforces package and
    // signature compatibility, and -r keeps data. Never use -d or uninstall.
    // With -S and no positional path, PackageManager reads stdin. Some
    // Android releases parse a bare "-" as an unknown option before install.
    char *args[]={"/system/bin/pm","install","-r","--user",(char *)user,
        "--pkg","land.otter.reeler","-S",size,NULL};
    int result=run_input(req,args,fd,180000,1);
    close(fd);return result;
}
static int component_ok(const char *p){
    size_t n=strlen(p); int slash=0;
    if(!n||n>250||!strchr(p,'.')) return 0;
    for(;*p;p++){
        if(*p=='/'){if(++slash>1)return 0;}
        else if(!isalnum((unsigned char)*p)&&*p!='.'&&*p!='_'&&*p!='$')return 0;
    }
    return slash==1;
}
static int integer(const char *s,int min,int max){
    if(!*s)return 0;
    for(const char *p=s;*p;p++)if(!isdigit((unsigned char)*p))return 0;
    errno=0;long n=strtol(s,NULL,10);
    return !errno&&n>=min&&n<=max;
}
// A single continuous encoder, independent of the command worker. Its pipe
// is drained by the same broker poll loop; no per-frame process or root grant.
static void stop_video(int notify) {
    if(video_fd>=0) close(video_fd);
    video_fd=-1;
    if(video_pid>0) {
        kill(video_pid,SIGKILL);
        while(waitpid(video_pid,NULL,0)<0 && errno==EINTR) {}
    }
    video_pid=-1;
    if(notify && video_token) printf("E %u\n",video_token);
    video_token=0;
}
static void pump_video(void) {
    unsigned char buffer[3072];
    ssize_t count=read(video_fd,buffer,sizeof(buffer));
    if(count>0) emit_binary('V',video_token,buffer,(size_t)count);
    else if(count==0 || (errno!=EINTR && errno!=EAGAIN)) stop_video(1);
}
static int start_legacy_video(unsigned token,const char *width,const char *height) {
    if(!token || !integer(width,16,1920) || !integer(height,16,1920)) return 2;
    stop_video(1);
    char size[32];
    snprintf(size,sizeof(size),"%dx%d",atoi(width),atoi(height));
    int fd[2];
    if(pipe(fd)) return 1;
    fcntl(fd[0],F_SETFD,FD_CLOEXEC);
    fcntl(fd[1],F_SETFD,FD_CLOEXEC);
    pid_t parent=getpid();
    pid_t pid=fork();
    if(pid<0){close(fd[0]);close(fd[1]);return 1;}
    if(pid==0){
        if(prctl(PR_SET_PDEATHSIG,SIGKILL)<0 || getppid()!=parent) _exit(126);
        close(fd[0]);
        int null=open("/dev/null",O_RDWR);
        if(null<0) _exit(126);
        dup2(null,0); dup2(fd[1],1); dup2(null,2);
        if(null>2) close(null);
        if(fd[1]>2) close(fd[1]);
        char *args[]={"/system/bin/screenrecord","--output-format=h264","--size",size,
            "--bit-rate","2500000","--time-limit","180","-",NULL};
        execv(args[0],args); _exit(127);
    }
    close(fd[1]);
    int flags=fcntl(fd[0],F_GETFL,0);
    if(flags>=0) fcntl(fd[0],F_SETFL,flags|O_NONBLOCK);
    video_fd=fd[0]; video_pid=pid; video_token=token;
    return 0;
}
// scrcpy is a version-pinned interactive capture server. Connect locally
// from the existing root broker; no adb daemon, LAN socket or second su.
static int start_interactive_video(unsigned token,const char *jar) {
    uint32_t scid;
    int random_fd=open("/dev/urandom",O_RDONLY|O_CLOEXEC);
    if(random_fd<0)return 1;
    ssize_t got=read(random_fd,&scid,sizeof(scid));
    close(random_fd);
    if(got!=(ssize_t)sizeof(scid))return 1;
    scid&=UINT32_C(0x7fffffff);
    char scid_arg[32];
    snprintf(scid_arg,sizeof(scid_arg),"scid=%08x",scid);
    struct sockaddr_un addr={0};
    addr.sun_family=AF_UNIX;
    int name_len=snprintf(addr.sun_path+1,sizeof(addr.sun_path)-1,"scrcpy_%08x",scid);
    if(name_len<=0 || (size_t)name_len>=sizeof(addr.sun_path)-1)return 1;
    socklen_t addrlen=(socklen_t)(offsetof(struct sockaddr_un,sun_path)+1+name_len);
    pid_t parent=getpid(),pid=fork();
    if(pid<0)return 1;
    if(pid==0){
        if(prctl(PR_SET_PDEATHSIG,SIGKILL)<0 || getppid()!=parent)_exit(126);
        int null=open("/dev/null",O_RDWR);
        if(null<0)_exit(126);
        dup2(null,0);dup2(null,1);dup2(null,2);if(null>2)close(null);
        if(setenv("CLASSPATH",jar,1))_exit(126);
        char *args[]={"/system/bin/app_process","/","com.genymobile.scrcpy.Server","3.3.4",
            scid_arg,"log_level=warn","tunnel_forward=true","video=true","audio=false","control=false",
            "cleanup=false","send_device_meta=false","send_dummy_byte=false","send_codec_meta=false",
            "send_frame_meta=true","video_codec=h264","max_size=960","max_fps=30",
            "video_bit_rate=2000000","video_codec_options=i-frame-interval=1",NULL};
        execv(args[0],args);_exit(127);
    }
    int fd=-1;
    for(int attempt=0;attempt<100;attempt++){
        if(waitpid(pid,NULL,WNOHANG)==pid)return 1;
        fd=socket(AF_UNIX,SOCK_STREAM|SOCK_CLOEXEC,0);
        if(fd<0)break;
        if(connect(fd,(struct sockaddr *)&addr,addrlen)==0)break;
        close(fd);fd=-1;
        struct timespec pause={0,25000000};nanosleep(&pause,NULL);
    }
    if(fd<0){kill(pid,SIGKILL);while(waitpid(pid,NULL,0)<0&&errno==EINTR){}return 1;}
    int flags=fcntl(fd,F_GETFL,0);
    if(flags>=0)fcntl(fd,F_SETFL,flags|O_NONBLOCK);
    video_fd=fd;video_pid=pid;video_token=token;
    return 0;
}
static int start_video(unsigned req,unsigned token,const char *width,const char *height,const char *jar) {
    if(!token || !integer(width,16,1920) || !integer(height,16,1920))return 2;
    stop_video(1);
    // The only executable asset accepted here is Reeler's bundled server.
    if(jar[0] && strcmp(jar,"legacy")!=0 && !strncmp(jar,"/data/",6) &&
        strstr(jar,"/land.otter.reeler/files/scrcpy-server-v3.3.4.jar") &&
        access(jar,R_OK)==0 && start_interactive_video(token,jar)==0){
        printf("D %u scrcpy\n",req);return 0;
    }
    int result=start_legacy_video(token,width,height);
    if(result==0)printf("D %u raw\n",req);
    return result;
}
static void command(char *line) {
    unsigned req=0, token=0;
    char op[32]={0}, a[256]={0}, b[256]={0};
    int fields=sscanf(line, "%u %31s %255s %255s", &req, op, a, b);
    if (fields < 2 || !req) return;
    int result=2;
    if (!strcmp(op,"check") && fields==2) result=geteuid()==0 ? 0 : 1;
    else if (!strcmp(op,"list") && fields==2) result=inventory(req);
    else if (!strcmp(op,"installupdate") && fields==3 && integer(a,0,99999)) result=install_update(req,a);
    else if (!strcmp(op,"grab") && fields==4 && sscanf(a,"%u",&token)==1) {
        // b is the path; the fifth field is the stable identifier.
        char identity[32]={0};
        if (sscanf(line,"%*u %*s %*s %*s %31s",identity)==1) result=grab_device(token,b,identity);
    } else if (!strcmp(op,"release") && fields==3 && sscanf(a,"%u",&token)==1) {
        for (int i=0;i<MAX_GRABS;i++) if(grabs[i].fd>=0 && grabs[i].token==token) release(&grabs[i],0);
        result=0;
    } else if (!strcmp(op,"screen") && fields==3 && (!strcmp(a,"on")||!strcmp(a,"off"))) {
        char *args[]={"/system/bin/input","keyevent",!strcmp(a,"on")?"224":"223",NULL};
        result=run(req,args);
    } else if (!strcmp(op,"dismisskeyguard") && fields==2) {
        char *args[]={"/system/bin/wm","dismiss-keyguard",NULL}; result=run(req,args);
    } else if (!strcmp(op,"launch") && fields==3 && component_ok(a)) {
        char *args[]={"/system/bin/cmd","activity","start-activity","--user","current","-W","-a","android.intent.action.MAIN","-c","android.intent.category.LAUNCHER","-n",a,NULL};
        result=run(req,args);
    } else if (!strcmp(op,"cameraaccess") && fields==2) {
        char *args[]={"/system/bin/pm","grant","--user","current","land.otter.reeler","android.permission.CAMERA",NULL}; result=run(req,args);
    } else if (!strcmp(op,"permission") && fields==3) {
        // No caller-controlled package, shell text or arbitrary permission.
        const char *permissions[]={
            "android.permission.BLUETOOTH_SCAN","android.permission.BLUETOOTH_CONNECT",
            "android.permission.BLUETOOTH_ADVERTISE","android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.ACCESS_FINE_LOCATION","android.permission.ACCESS_BACKGROUND_LOCATION",
            "android.permission.POST_NOTIFICATIONS",NULL};
        const char *names[]={"scan","connect","advertise","coarse","fine","background","notifications"};
        for(int i=0;permissions[i];i++) if(!strcmp(a,names[i])){
            char *args[]={"/system/bin/pm","grant","--user","current","land.otter.reeler",(char *)permissions[i],NULL};
            result=run(req,args);break;
        }
    } else if (!strcmp(op,"bluetoothenable") && fields==2) {
        char *args[]={"/system/bin/svc","bluetooth","enable",NULL};result=run(req,args);
    } else if (!strcmp(op,"blescanpolicy") && fields==2) {
        // Dedicated appliance policy, no caller-controlled shell arguments.
        // Match AOSP's 100 ms / 100 ms low-latency mode even when Android
        // selects a lower power mode. AOSP's configurable timeout is a long.
        // Read back settings; this cannot prove vendor firmware uses them.
        char *args[]={"/system/bin/sh","-c",
            "changed=0; "
            "apply() { kind=$1; shift; before=$1; shift; for pair in \"$@\"; do key=${pair%=*}; value=${pair#*=}; "
            "if ! printf '%s\\n' \"$before\" | grep -Fxq \"$pair\"; then "
            "if [ \"$kind\" = global ]; then settings put global \"$key\" \"$value\" || return 1; "
            "else device_config put bluetooth \"$key\" \"$value\" || return 1; fi; changed=1; fi; done; }; "
            "verify() { actual=$1; shift; for pair in \"$@\"; do "
            "if ! printf '%s\\n' \"$actual\" | grep -Fxq \"$pair\"; then echo \"Readback failed: $pair\"; return 1; fi; done; }; "
            "set -- ble_scan_low_power_interval_ms=100 ble_scan_low_power_window_ms=100 ble_scan_balanced_interval_ms=100 ble_scan_balanced_window_ms=100 ble_scan_low_latency_interval_ms=100 ble_scan_low_latency_window_ms=100; "
            "before=$(settings list global) || exit 1; apply global \"$before\" \"$@\" || exit 1; "
            "actual=$(settings list global) || exit 1; verify \"$actual\" \"$@\" || exit 1; "
            "set -- screen_off_low_power_interval_millis=100 screen_off_low_power_window_millis=100 screen_off_balanced_interval_millis=100 screen_off_balanced_window_millis=100 scan_timeout_millis=315360000000; "
            "before=$(device_config list bluetooth) || exit 1; apply bluetooth \"$before\" \"$@\" || exit 1; "
            "actual=$(device_config list bluetooth) || exit 1; verify \"$actual\" \"$@\" || exit 1; "
            "if [ \"$changed\" = 1 ]; then echo Configured; else echo Unchanged; fi",NULL};
        result=run(req,args);
    } else if (!strcmp(op,"locationenable") && fields==2) {
        // Android 11+ exposes the location service shell command. Older
        // releases use the secure setting for the current user.
        char *args[]={"/system/bin/sh","-c",
            "sdk=$(getprop ro.build.version.sdk); "
            "if [ \"$sdk\" -ge 30 ]; then cmd location set-location-enabled true --user current; "
            "else settings --user current put secure location_mode 3; fi",NULL};
        result=run(req,args);
    } else if (!strcmp(op,"batteryexempt") && fields==2) {
        char *args[]={"/system/bin/cmd","deviceidle","whitelist","+land.otter.reeler",NULL};
        result=run(req,args);
    } else if (!strcmp(op,"booth") && fields==2) {
        char *args[]={"/system/bin/cmd","activity","start-activity","--user","current","-W","-n","land.otter.reeler/.PhotoBoothActivity",NULL}; result=run(req,args);
    } else if (!strcmp(op,"editor") && fields==2) {
        char *args[]={"/system/bin/cmd","activity","start-activity","--user","current","-W","-n","land.otter.reeler/.MainActivity",NULL};
        result=run(req,args);
    } else if (!strcmp(op,"video") && fields==4 && sscanf(a,"%u",&token)==1) {
        char height[16]={0},jar[256]={0};
        if(sscanf(line,"%*u %*s %*s %*s %15s %255s",height,jar)>=1) result=start_video(req,token,b,height,jar);
    } else if (!strcmp(op,"stopvideo") && fields==3 && sscanf(a,"%u",&token)==1) {
        if(token==video_token) stop_video(1);
        result=0;
    } else if (!strcmp(op,"tap") && fields==4 && integer(a,0,8192)&&integer(b,0,8192)) {
        char *args[]={"/system/bin/input","tap",a,b,NULL}; result=run(req,args);
    } else if (!strcmp(op,"swipe") && fields==4) {
        char x[16]={0},y[16]={0},ms[16]={0};
        if(sscanf(line,"%*u %*s %*s %*s %15s %15s %15s",x,y,ms)==3&&
            integer(a,0,8192)&&integer(b,0,8192)&&integer(x,0,8192)&&integer(y,0,8192)&&integer(ms,50,3000)){
            char *args[]={"/system/bin/input","swipe",a,b,x,y,ms,NULL};result=run(req,args);
        }
    } else if (!strcmp(op,"desktopkey") && fields==3 && (!strcmp(a,"3")||!strcmp(a,"4")||!strcmp(a,"187"))) {
        char *args[]={"/system/bin/input","keyevent",a,NULL};result=run(req,args);
    } else if (!strcmp(op,"key") && fields==3) {
        // A small set of ordinary foreground navigation/media keys.
        const char *keys[]={"4","19","20","21","22","23","62","66","85","86","87","88","126","127",NULL};
        for(int i=0;keys[i];i++) if(!strcmp(a,keys[i])) {
            char *args[]={"/system/bin/input","keyevent",a,NULL}; result=run(req,args); break;
        }
    } else if (!strcmp(op,"overlay") && fields==2) {
        char *args[]={"/system/bin/cmd","appops","set","--user","current","land.otter.reeler","SYSTEM_ALERT_WINDOW","allow",NULL};
        result=run(req,args);
    } else if (!strcmp(op,"accessibility") && fields==2) {
        char *args[]={"/system/bin/sh","-c",
            "old=$(settings --user current get secure enabled_accessibility_services); "
            "case \":$old:\" in *:land.otter.reeler/land.otter.reeler.MediaAccess:*|*:land.otter.reeler/.MediaAccess:*) ;; *) "
            "if [ -z \"$old\" ] || [ \"$old\" = null ]; then old=land.otter.reeler/land.otter.reeler.MediaAccess; "
            "else old=\"$old:land.otter.reeler/land.otter.reeler.MediaAccess\"; fi; "
            "settings --user current put secure enabled_accessibility_services \"$old\" || exit 1;; esac; "
            "settings --user current put secure accessibility_enabled 1",NULL};
        result=run(req,args);
    }
    printf("R %u %d\n",req,result);
}
static int serve(void) {
    for(int i=0;i<MAX_GRABS;i++) grabs[i].fd=-1;
    char line[1024]; size_t length=0; int overflow=0;
    for (;;) {
        struct pollfd fds[MAX_GRABS+2];
        fds[0]=(struct pollfd){STDIN_FILENO,POLLIN,0};
        for(int i=0;i<MAX_GRABS;i++) fds[i+1]=(struct pollfd){grabs[i].fd,POLLIN,0};
        fds[MAX_GRABS+1]=(struct pollfd){video_fd,POLLIN,0};
        unsigned polled_video=video_token;
        int n=poll(fds,MAX_GRABS+2,-1);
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
        if(video_fd>=0 && polled_video==video_token && fds[MAX_GRABS+1].fd==video_fd) {
            if(fds[MAX_GRABS+1].revents & (POLLIN|POLLHUP|POLLERR|POLLNVAL)) {
                pump_video();
            }
        }
        for(int i=0;i<MAX_GRABS;i++) {
            if(grabs[i].fd<0 || fds[i+1].fd!=grabs[i].fd) continue;
            if(fds[i+1].revents & (POLLERR|POLLHUP|POLLNVAL)) release(&grabs[i],1);
            else if(fds[i+1].revents & POLLIN) input_event(&grabs[i]);
        }
    }
    stop_video(0);
    for(int i=0;i<MAX_GRABS;i++) release(&grabs[i],0);
    return 0;
}
int main(int argc, char **argv) {
    setvbuf(stdout,NULL,_IOLBF,0);
    if(argc==2 && !strcmp(argv[1],"list")) return inventory(0);
    if(argc==2 && !strcmp(argv[1],"serve")) return serve();
    return 2;
}
