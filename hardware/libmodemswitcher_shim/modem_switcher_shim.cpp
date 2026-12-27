#define LOG_TAG "modemswitcher_shim"
#ifndef _LARGEFILE64_SOURCE
#define _LARGEFILE64_SOURCE 1
#endif

#include <dlfcn.h>
#include <errno.h>
#include <limits.h>
#include <linux/magic.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/vfs.h>

#include <log/log.h>

#ifndef OVERLAYFS_SUPER_MAGIC
#define OVERLAYFS_SUPER_MAGIC 0x794c7630
#endif

#ifndef TMPFS_MAGIC
#define TMPFS_MAGIC 0x01021994
#endif

namespace {

constexpr const char kModemDir[] = "/system/etc/customization/modem";
constexpr size_t kModemDirLen = sizeof(kModemDir) - 1;
constexpr const char kModemDirPrefix[] = "/system/etc/customization/modem/";
constexpr size_t kModemDirPrefixLen = sizeof(kModemDirPrefix) - 1;

using StatFn = int (*)(const char*, struct stat*);
using Stat64Fn = int (*)(const char*, struct stat64*);

thread_local bool sInShim = false;

StatFn getRealStat() {
    static StatFn fn = reinterpret_cast<StatFn>(dlsym(RTLD_NEXT, "stat"));
    return fn;
}

Stat64Fn getRealStat64() {
    static Stat64Fn fn = reinterpret_cast<Stat64Fn>(dlsym(RTLD_NEXT, "stat64"));
    return fn;
}

bool isWithinModemDir(const char* path) {
    if (path == nullptr) {
        return false;
    }
    if (strncmp(path, kModemDir, kModemDirLen) != 0) {
        return false;
    }
    const char next = path[kModemDirLen];
    return next == '\0' || next == '/';
}

// On Linux 4.4 (which predates overlayfs xino), directories on an overlaid
// /system report the overlayfs pseudo-device whilst untouched lower-layer files
// keep the underlying ext4 st_dev. Magic-mount similarly puts the directory on
// tmpfs whilst bind-mounting individual files from ext4. Sony's
// sony-modem-switcher checks st_dev(file) == st_dev(dir) to guard against
// path escapes, which falsely fails with ERROR [189] under overlayfs/tmpfs.
//
// When /system/etc/customization/modem is backed by overlayfs or tmpfs, verify
// via realpath() that the target stays strictly inside that directory and align
// its reported st_dev to match the directory's st_dev (matching Linux 5.10 xino
// behaviour whilst preserving path-escape protection).
void normaliseOverlaidModemDev(const char* path, dev_t* devOut) {
    if (devOut == nullptr || !isWithinModemDir(path)) {
        return;
    }

    const int savedErrno = errno;
    sInShim = true;

    struct statfs sfs = {};
    if (statfs(kModemDir, &sfs) == 0 &&
        (static_cast<unsigned long>(sfs.f_type) == OVERLAYFS_SUPER_MAGIC ||
         static_cast<unsigned long>(sfs.f_type) == TMPFS_MAGIC)) {
        char resolved[PATH_MAX];
        if (realpath(path, resolved) != nullptr &&
            (strcmp(resolved, kModemDir) == 0 ||
             strncmp(resolved, kModemDirPrefix, kModemDirPrefixLen) == 0)) {
            StatFn realStat = getRealStat();
            struct stat dirSt = {};
            if (realStat != nullptr && realStat(kModemDir, &dirSt) == 0 &&
                *devOut != dirSt.st_dev) {
                ALOGI("Aligned st_dev for %s (%llu -> %llu) on overlaid modem dir",
                      path, static_cast<unsigned long long>(*devOut),
                      static_cast<unsigned long long>(dirSt.st_dev));
                *devOut = dirSt.st_dev;
            }
        }
    }

    sInShim = false;
    errno = savedErrno;
}

}  // namespace

extern "C" {

int stat(const char* path, struct stat* buf) {
    StatFn realStat = getRealStat();
    if (realStat == nullptr) {
        errno = ENOSYS;
        return -1;
    }
    const int rc = realStat(path, buf);
    if (rc == 0 && !sInShim) {
        normaliseOverlaidModemDev(path, &buf->st_dev);
    }
    return rc;
}

int stat64(const char* path, struct stat64* buf) {
    Stat64Fn realStat64 = getRealStat64();
    if (realStat64 == nullptr) {
        errno = ENOSYS;
        return -1;
    }
    const int rc = realStat64(path, buf);
    if (rc == 0 && !sInShim) {
        normaliseOverlaidModemDev(path, &buf->st_dev);
    }
    return rc;
}

}  // extern "C"
