#include "cardaccess.h"

#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <link.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <unistd.h>

#include <atomic>
#include <map>
#include <mutex>
#include <string>
#include <utility>

namespace {
CardBackend card;

// The C library's own functions. Kept scrambled, so that redirecting does not
// find and change these copies too.
constexpr uintptr_t SCRAMBLE = 0x5a5a5a5a;
enum { OPEN, OPEN_2, OPENAT, FOPEN, UNLINK, UNLINKAT, REMOVE, RMDIR, RENAME, RENAMEAT, MKDIR, ACCESS, FACCESSAT,
       STAT, LSTAT, TRUNCATE, MKSTEMP, CHMOD, DLOPEN, COUNT };
const char* const NAMES[COUNT] = { "open", "__open_2", "openat", "fopen", "unlink", "unlinkat", "remove", "rmdir", "rename",
                                   "renameat", "mkdir", "access", "faccessat", "stat", "lstat", "truncate",
                                   "mkstemp", "chmod", "dlopen" };
uintptr_t saved[COUNT];

template<typename F>
F* real(int which)
{
    return reinterpret_cast<F*>(saved[which] ^ SCRAMBLE);
}

// Android hands out descriptors that may see a file under another device and
// inode number than its path does, and SQLite compares the two
std::mutex seenLock;
std::map<std::string, std::pair<dev_t, ino_t> > seen;
std::atomic<bool> anySeen { false };   // stat stays untouched until a card is written

void forget(const char* path)
{
    std::lock_guard<std::mutex> lock(seenLock);
    seen.erase(path);
}

bool refused(const char* path)
{
    const int error = errno;
    const bool yes = (error == EACCES || error == EPERM || error == EROFS) && path && card.granted(path);
    errno = error;
    return yes;
}

// The full path of a name given relative to an open folder
std::string full(int folder, const char* path)
{
    if (!path || path[0] == '/') {
        return path ? path : "";
    }
    char link[64];
    char where[PATH_MAX];
    if (folder == AT_FDCWD) {
        snprintf(link, sizeof link, "/proc/self/cwd");
    } else {
        snprintf(link, sizeof link, "/proc/self/fd/%d", folder);
    }
    const int error = errno;
    const ssize_t length = readlink(link, where, sizeof where - 1);
    errno = error;
    if (length <= 0) {
        return path;
    }
    return std::string(where, static_cast<size_t>(length)) + "/" + path;
}

int openOnCard(const char* path, int flags)
{
    struct stat there;
    const bool exists = real<int(const char*, struct stat*)>(STAT)(path, &there) == 0;
    if (!exists && !(flags & O_CREAT)) {
        errno = ENOENT;
        return -1;
    }
    if (exists && (flags & O_CREAT) && (flags & O_EXCL)) {
        errno = EEXIST;
        return -1;
    }
    const int fd = card.openFile(path, (flags & O_TRUNC) ? 1 : 0);
    if (fd < 0) {
        errno = EACCES;
        return -1;
    }
    if (flags & O_APPEND) {
        fcntl(fd, F_SETFL, fcntl(fd, F_GETFL) | O_APPEND);
    }
    if (flags & O_CLOEXEC) {
        fcntl(fd, F_SETFD, FD_CLOEXEC);
    }
    struct stat opened;
    if (fstat(fd, &opened) == 0) {
        std::lock_guard<std::mutex> lock(seenLock);
        seen[path] = { opened.st_dev, opened.st_ino };
        anySeen = true;
    }
    return fd;
}

bool changes(int flags)
{
#ifdef O_TMPFILE
    if ((flags & O_TMPFILE) == O_TMPFILE) {
        return false;
    }
#endif
    return (flags & O_ACCMODE) != O_RDONLY || (flags & (O_CREAT | O_TRUNC));
}

int hookOpen(const char* path, int flags, ...)
{
    mode_t mode = 0;
    if (flags & O_CREAT) {
        va_list args;
        va_start(args, flags);
        mode = static_cast<mode_t>(va_arg(args, int));
        va_end(args);
    }
    const int fd = real<int(const char*, int, ...)>(OPEN)(path, flags, mode);
    return fd < 0 && changes(flags) && refused(path) ? openOnCard(path, flags) : fd;
}

int hookOpen2(const char* path, int flags)
{
    return hookOpen(path, flags);
}

int hookOpenat(int folder, const char* path, int flags, ...)
{
    mode_t mode = 0;
    if (flags & O_CREAT) {
        va_list args;
        va_start(args, flags);
        mode = static_cast<mode_t>(va_arg(args, int));
        va_end(args);
    }
    const int fd = real<int(int, const char*, int, ...)>(OPENAT)(folder, path, flags, mode);
    if (fd < 0 && changes(flags) && path) {
        const std::string name = full(folder, path);
        if (refused(name.c_str())) {
            return openOnCard(name.c_str(), flags);
        }
    }
    return fd;
}

FILE* hookFopen(const char* path, const char* mode)
{
    FILE* file = real<FILE*(const char*, const char*)>(FOPEN)(path, mode);
    if (file || !mode || !strpbrk(mode, "wa+") || !refused(path)) {
        return file;
    }
    const bool both = strchr(mode, '+') != nullptr;
    int flags = both ? O_RDWR : O_WRONLY;
    if (mode[0] == 'w') {
        flags |= O_CREAT | O_TRUNC;
    } else if (mode[0] == 'a') {
        flags |= O_CREAT | O_APPEND;
    }
    if (strchr(mode, 'x')) {
        flags |= O_EXCL;
    }
    if (strchr(mode, 'e')) {
        flags |= O_CLOEXEC;
    }
    const int fd = openOnCard(path, flags);
    if (fd < 0) {
        return nullptr;
    }
    const char first[] = { mode[0], both ? '+' : '\0', '\0' };
    file = fdopen(fd, first);
    if (!file) {
        close(fd);
    }
    return file;
}

int removeOnCard(const char* path)
{
    struct stat there;
    if (real<int(const char*, struct stat*)>(LSTAT)(path, &there) != 0) {
        return -1;
    }
    if (card.removeFile(path) != 0) {
        errno = EACCES;
        return -1;
    }
    forget(path);
    return 0;
}

bool emptyFolder(const char* path)
{
    DIR* folder = opendir(path);
    if (!folder) {
        return false;
    }
    bool empty = true;
    while (const dirent* entry = readdir(folder)) {
        if (strcmp(entry->d_name, ".") != 0 && strcmp(entry->d_name, "..") != 0) {
            empty = false;
            break;
        }
    }
    closedir(folder);
    return empty;
}

// Android deletes a folder with everything in it, rmdir must not
int removeFolderOnCard(const char* path)
{
    if (!emptyFolder(path)) {
        errno = ENOTEMPTY;
        return -1;
    }
    return removeOnCard(path);
}

int hookUnlink(const char* path)
{
    const int result = real<int(const char*)>(UNLINK)(path);
    if (result == 0) {
        forget(path);
        return 0;
    }
    return refused(path) ? removeOnCard(path) : result;
}

int hookRmdir(const char* path)
{
    const int result = real<int(const char*)>(RMDIR)(path);
    return result != 0 && refused(path) ? removeFolderOnCard(path) : result;
}

int hookUnlinkat(int folder, const char* path, int flags)
{
    const int result = real<int(int, const char*, int)>(UNLINKAT)(folder, path, flags);
    if (result != 0 && path) {
        const std::string name = full(folder, path);
        if (refused(name.c_str())) {
            return (flags & AT_REMOVEDIR) ? removeFolderOnCard(name.c_str()) : removeOnCard(name.c_str());
        }
    }
    return result;
}

int hookRemove(const char* path)
{
    struct stat there;
    if (real<int(const char*, struct stat*)>(LSTAT)(path, &there) == 0 && S_ISDIR(there.st_mode)) {
        return hookRmdir(path);
    }
    return hookUnlink(path);
}

int renameOnCard(const char* from, const char* to)
{
    if (card.renameFile(from, to) != 0) {
        errno = EACCES;
        return -1;
    }
    forget(from);
    forget(to);
    return 0;
}

int hookRename(const char* from, const char* to)
{
    const int result = real<int(const char*, const char*)>(RENAME)(from, to);
    if (result == 0) {
        forget(from);
        forget(to);
        return 0;
    }
    return refused(from) && card.granted(to) ? renameOnCard(from, to) : result;
}

int hookRenameat(int fromFolder, const char* from, int toFolder, const char* to)
{
    const int result = real<int(int, const char*, int, const char*)>(RENAMEAT)(fromFolder, from, toFolder, to);
    if (result != 0 && from && to) {
        const std::string source = full(fromFolder, from);
        if (refused(source.c_str())) {
            const std::string target = full(toFolder, to);
            if (card.granted(target.c_str())) {
                return renameOnCard(source.c_str(), target.c_str());
            }
        }
    }
    return result;
}

int hookMkdir(const char* path, mode_t mode)
{
    const int result = real<int(const char*, mode_t)>(MKDIR)(path, mode);
    if (result == 0 || !refused(path)) {
        return result;
    }
    struct stat there;
    if (real<int(const char*, struct stat*)>(STAT)(path, &there) == 0) {
        errno = EEXIST;
        return -1;
    }
    if (card.makeFolder(path) != 0) {
        errno = EACCES;
        return -1;
    }
    return 0;
}

int hookAccess(const char* path, int mode)
{
    const int result = real<int(const char*, int)>(ACCESS)(path, mode);
    return result != 0 && (mode & W_OK) && refused(path) ? 0 : result;
}

int hookFaccessat(int folder, const char* path, int mode, int flags)
{
    const int result = real<int(int, const char*, int, int)>(FACCESSAT)(folder, path, mode, flags);
    if (result != 0 && (mode & W_OK) && path && refused(full(folder, path).c_str())) {
        return 0;
    }
    return result;
}

int statOf(int which, const char* path, struct stat* out)
{
    const int result = real<int(const char*, struct stat*)>(which)(path, out);
    if (result == 0 && anySeen) {
        std::lock_guard<std::mutex> lock(seenLock);
        const auto found = seen.find(path);
        if (found != seen.end()) {
            out->st_dev = found->second.first;
            out->st_ino = found->second.second;
        }
    }
    return result;
}

int hookStat(const char* path, struct stat* out)
{
    return statOf(STAT, path, out);
}

int hookLstat(const char* path, struct stat* out)
{
    return statOf(LSTAT, path, out);
}

int hookTruncate(const char* path, off_t length)
{
    const int result = real<int(const char*, off_t)>(TRUNCATE)(path, length);
    if (result == 0 || !refused(path)) {
        return result;
    }
    const int fd = openOnCard(path, O_WRONLY);
    if (fd < 0) {
        return -1;
    }
    const int done = ftruncate(fd, length);
    close(fd);
    return done;
}

// The C library opens the file by itself here, so it has to be done again
int hookMkstemp(char* name)
{
    const int result = real<int(char*)>(MKSTEMP)(name);
    if (result >= 0 || !refused(name)) {
        return result;
    }
    const size_t length = strlen(name);
    if (length < 6) {
        errno = EINVAL;
        return -1;
    }
    static const char letters[] = "abcdefghijklmnopqrstuvwxyz0123456789";
    for (int attempt = 0; attempt < 100; ++attempt) {
        unsigned char random[6];
        const int source = real<int(const char*, int, ...)>(OPEN)("/dev/urandom", O_RDONLY);
        const bool drawn = source >= 0 && read(source, random, sizeof random) == sizeof random;
        if (source >= 0) {
            close(source);
        }
        if (!drawn) {
            return -1;
        }
        for (int i = 0; i < 6; ++i) {
            name[length - 6 + i] = letters[random[i] % 36];
        }
        const int fd = openOnCard(name, O_RDWR | O_CREAT | O_EXCL);
        if (fd >= 0 || errno != EEXIST) {
            return fd;
        }
    }
    return -1;
}

// Cards have no permissions to set
int hookChmod(const char* path, mode_t mode)
{
    const int result = real<int(const char*, mode_t)>(CHMOD)(path, mode);
    return result != 0 && refused(path) ? 0 : result;
}

int redirectAll();

// What is loaded later, as FFmpeg and Qt's plugins are, gets the same treatment
void* hookDlopen(const char* name, int flags)
{
    void* library = real<void*(const char*, int)>(DLOPEN)(name, flags);
    if (library) {
        redirectAll();
    }
    return library;
}

struct Redirect {
    uintptr_t from;
    uintptr_t to;
};

struct Job {
    Redirect list[COUNT];
    const char* libraries;
    int changed;
};

int redirectLibrary(dl_phdr_info* info, size_t, void* data)
{
    Job& job = *static_cast<Job*>(data);
    const char* name = info->dlpi_name;
    if (!name || !strstr(name, job.libraries) || strstr(name, "/libc.so") || strstr(name, "/ld-")) {
        return 0;
    }
    const uintptr_t page = static_cast<uintptr_t>(sysconf(_SC_PAGESIZE));
    uintptr_t fixedStart = 0, fixedEnd = 0;   // read-only once loaded
    for (int i = 0; i < info->dlpi_phnum; ++i) {
        const auto& part = info->dlpi_phdr[i];
        if (part.p_type == PT_GNU_RELRO) {
            fixedStart = (info->dlpi_addr + part.p_vaddr) & ~(page - 1);
            fixedEnd = (info->dlpi_addr + part.p_vaddr + part.p_memsz) & ~(page - 1);
        }
    }
    for (int i = 0; i < info->dlpi_phnum; ++i) {
        const auto& part = info->dlpi_phdr[i];
        if (part.p_type != PT_LOAD || !(part.p_flags & PF_W)) {
            continue;
        }
        const uintptr_t start = (info->dlpi_addr + part.p_vaddr + sizeof(uintptr_t) - 1) & ~(sizeof(uintptr_t) - 1);
        const uintptr_t end = info->dlpi_addr + part.p_vaddr + part.p_memsz;
        for (uintptr_t at = start; at + sizeof(uintptr_t) <= end; at += sizeof(uintptr_t)) {
            uintptr_t* word = reinterpret_cast<uintptr_t*>(at);
            for (const Redirect& redirect : job.list) {
                if (!redirect.from || *word != redirect.from) {
                    continue;
                }
                void* const around = reinterpret_cast<void*>(at & ~(page - 1));
                const bool fixed = at >= fixedStart && at < fixedEnd;
                if (fixed && mprotect(around, page, PROT_READ | PROT_WRITE) != 0) {
                    break;
                }
                __atomic_store_n(word, redirect.to, __ATOMIC_RELAXED);
                if (fixed) {
                    mprotect(around, page, PROT_READ);
                }
                ++job.changed;
                break;
            }
        }
    }
    return 0;
}

std::string librariesFilter;
uintptr_t hooked[COUNT];
// The list is put together on the stack each time: kept in the library's data,
// the addresses to look for would themselves be found and replaced. Two threads
// cannot be in here at once: dl_iterate_phdr holds the loader's lock while it
// calls back, and a lock of our own could deadlock against that one
int redirectAll()
{
    Job job {};
    for (int i = 0; i < COUNT; ++i) {
        job.list[i] = { saved[i] ^ SCRAMBLE, hooked[i] };
    }
    job.libraries = librariesFilter.c_str();
    dl_iterate_phdr(redirectLibrary, &job);
    return job.changed;
}
}

int cardInstall(const CardBackend& backend, const char* libraries)
{
    static bool done = false;
    if (done) {
        return 0;
    }
    done = true;
    card = backend;
    librariesFilter = libraries;

    const uintptr_t hooks[COUNT] = {
        reinterpret_cast<uintptr_t>(&hookOpen), reinterpret_cast<uintptr_t>(&hookOpen2),
        reinterpret_cast<uintptr_t>(&hookOpenat), reinterpret_cast<uintptr_t>(&hookFopen),
        reinterpret_cast<uintptr_t>(&hookUnlink), reinterpret_cast<uintptr_t>(&hookUnlinkat),
        reinterpret_cast<uintptr_t>(&hookRemove), reinterpret_cast<uintptr_t>(&hookRmdir),
        reinterpret_cast<uintptr_t>(&hookRename), reinterpret_cast<uintptr_t>(&hookRenameat),
        reinterpret_cast<uintptr_t>(&hookMkdir), reinterpret_cast<uintptr_t>(&hookAccess),
        reinterpret_cast<uintptr_t>(&hookFaccessat), reinterpret_cast<uintptr_t>(&hookStat),
        reinterpret_cast<uintptr_t>(&hookLstat), reinterpret_cast<uintptr_t>(&hookTruncate),
        reinterpret_cast<uintptr_t>(&hookMkstemp), reinterpret_cast<uintptr_t>(&hookChmod),
        reinterpret_cast<uintptr_t>(&hookDlopen),
    };
    for (int i = 0; i < COUNT; ++i) {
        saved[i] = reinterpret_cast<uintptr_t>(dlsym(RTLD_DEFAULT, NAMES[i])) ^ SCRAMBLE;
        hooked[i] = hooks[i];
    }
    return redirectAll();
}
