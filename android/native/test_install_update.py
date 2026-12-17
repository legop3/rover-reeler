#!/usr/bin/env python3
"""Exercise the production broker's install command and real stdin subprocess.

Only filesystem/Android executable boundaries are redirected by the host
linker. Production builds have no override, and no shell or extra argument
is accepted by the broker.
"""
import os
from pathlib import Path
import subprocess
import select
import tempfile

NATIVE = Path(__file__).resolve().parent
WRAPPER = r'''
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

int __real_open(const char *, int, ...);
int __real_execv(const char *, char *const []);

int __wrap_open(const char *path, int flags, ...) {
    char expected[160];
    snprintf(expected, sizeof(expected),
             "/data/user/%s/land.otter.reeler/files/reeler-update.apk",
             getenv("TEST_REELER_USER"));
    if (!strcmp(path, expected)) path = getenv("TEST_STAGED_APK");
    if (flags & O_CREAT) {
        va_list ap;
        va_start(ap, flags);
        int mode = va_arg(ap, int);
        va_end(ap);
        return __real_open(path, flags, mode);
    }
    return __real_open(path, flags);
}

int __wrap_execv(const char *path, char *const argv[]) {
    if (!strcmp(path, "/system/bin/pm"))
        return __real_execv(getenv("TEST_PM"), argv);
    errno = EPERM;
    return -1;
}
'''
PM = r'''#!/usr/bin/env python3
import os
import sys

payload = bytes(range(256)) * 1024
expected = ["install", "-r", "--user", os.environ["TEST_REELER_USER"],
            "--pkg", "land.otter.reeler", "-S", str(len(payload))]
if sys.argv[1:] != expected:
    print("Unexpected install arguments:", sys.argv[1:])
    sys.exit(2)
if sys.stdin.buffer.read() != payload:
    print("Incomplete or incorrect APK input")
    sys.exit(3)
if os.environ.get("TEST_PM_FAIL") == "1":
    print("Failure [INSTALL_FAILED_INVALID_APK]")
    sys.exit(1)
print("Success")
'''

def main():
    with tempfile.TemporaryDirectory(prefix="reeler-installer-") as tmp:
        root = Path(tmp)
        wrapper = root / "wrapper.c"
        wrapper.write_text(WRAPPER)
        pm = root / "pm"
        pm.write_text(PM)
        pm.chmod(0o700)
        broker = root / "broker"
        subprocess.run(["cc", "-std=c11", "-D_GNU_SOURCE", "-Wall", "-Wextra",
                        "-Werror", str(NATIVE / "controller.c"), str(wrapper),
                        "-Wl,--wrap=open", "-Wl,--wrap=execv", "-o", str(broker)],
                       check=True)
        apk = root / "staged.apk"
        user = str(os.getuid() // 100000)
        env = dict(os.environ, TEST_REELER_USER=user, TEST_STAGED_APK=str(apk),
                   TEST_PM=str(pm), TEST_PM_FAIL="0")

        def request(command, fail=False):
            # Keep the parent pipe open until the reply, just like RootAccess.
            # The broker deliberately exits on parent EOF, even if data is queued.
            with subprocess.Popen([str(broker), "serve"], stdin=subprocess.PIPE,
                                  stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                  bufsize=0, env=dict(env, TEST_PM_FAIL="1" if fail else "0")) as proc:
                try:
                    proc.stdin.write((command+"\n").encode())
                    lines = []
                    while True:
                        if not select.select([proc.stdout], [], [], 10)[0]:
                            raise AssertionError("Broker reply timed out")
                        line = proc.stdout.readline().decode().strip()
                        assert line, "Broker exited without a reply"
                        lines.append(line)
                        if line.startswith("R "):
                            break
                    proc.stdin.close()
                    assert proc.wait(timeout=5) == 0
                    return lines
                finally:
                    if proc.poll() is None:
                        proc.kill()
                        proc.wait(timeout=5)

        command = "1 installupdate " + user
        apk.write_bytes(bytes(range(256)) * 1024)
        assert request(command) == ["D 1 Success", "R 1 0"]
        assert request(command, fail=True) == [
            "D 1 Failure [INSTALL_FAILED_INVALID_APK]", "R 1 1"]
        assert request(command + " /tmp/other.apk") == ["R 1 2"]
        apk.unlink()
        assert request(command) == ["D 1 Staged Reeler APK unavailable", "R 1 1"]
        apk.touch()
        assert request(command) == ["D 1 Invalid staged Reeler APK", "R 1 1"]
        with apk.open("wb") as out:
            out.truncate(200 * 1024 * 1024 + 1)
        assert request(command) == ["D 1 Invalid staged Reeler APK", "R 1 1"]
        apk.unlink()
        target = root / "other.apk"
        target.write_bytes(bytes(range(256)) * 1024)
        apk.symlink_to(target)
        assert request(command) == ["D 1 Staged Reeler APK unavailable", "R 1 1"]
        print("Native installer command, stdin transfer and rejection tests passed")

if __name__ == "__main__":
    main()
