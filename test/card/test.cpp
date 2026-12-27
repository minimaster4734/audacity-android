#include "cardaccess.h"

#include <sqlite3.h>

#include <cassert>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <fcntl.h>
#include <fstream>
#include <string>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>

static std::string root;
static int link_;

struct Request { char what; int truncate; char a[512]; char b[512]; };

static int ask(char what, const char* a, const char* b, int truncate)
{
    Request r {};
    r.what = what;
    r.truncate = truncate;
    snprintf(r.a, sizeof r.a, "%s", a);
    snprintf(r.b, sizeof r.b, "%s", b);
    assert(write(link_, &r, sizeof r) == sizeof r);
    int result = -1;
    char control[CMSG_SPACE(sizeof(int))] = {};
    iovec io { &result, sizeof result };
    msghdr m {};
    m.msg_iov = &io;
    m.msg_iovlen = 1;
    m.msg_control = control;
    m.msg_controllen = sizeof control;
    assert(recvmsg(link_, &m, 0) == sizeof result);
    if (what == 'o' && result == 0) {
        memcpy(&result, CMSG_DATA(CMSG_FIRSTHDR(&m)), sizeof result);
    }
    return result;
}

static void helper(int from)
{
    Request r;
    umask(022);
    while (read(from, &r, sizeof r) == sizeof r) {
        int result = -1, fd = -1;
        if (r.what == 'o') {
            fd = open(r.a, O_RDWR | O_CREAT | (r.truncate ? O_TRUNC : 0), 0644);
            result = fd < 0 ? -1 : 0;
        } else if (r.what == 'd') {
            result = remove(r.a);
        } else if (r.what == 'r') {
            result = rename(r.a, r.b);
        } else if (r.what == 'm') {
            result = mkdir(r.a, 0755);
        }
        char control[CMSG_SPACE(sizeof(int))] = {};
        iovec io { &result, sizeof result };
        msghdr m {};
        m.msg_iov = &io;
        m.msg_iovlen = 1;
        if (fd >= 0) {
            m.msg_control = control;
            m.msg_controllen = sizeof control;
            cmsghdr* c = CMSG_FIRSTHDR(&m);
            c->cmsg_level = SOL_SOCKET;
            c->cmsg_type = SCM_RIGHTS;
            c->cmsg_len = CMSG_LEN(sizeof fd);
            memcpy(CMSG_DATA(c), &fd, sizeof fd);
        }
        sendmsg(from, &m, 0);
        if (fd >= 0) {
            close(fd);
        }
    }
}

static int granted(const char* p) { return strncmp(p, root.c_str(), root.size()) == 0; }
static int openFile(const char* p, int t) { return ask('o', p, "", t); }
static int removeFile(const char* p) { return ask('d', p, "", 0); }
static int renameFile(const char* a, const char* b) { return ask('r', a, b, 0); }
static int makeFolder(const char* p) { return ask('m', p, "", 0); }

static std::string contents(const std::string& path)
{
    std::ifstream in(path);
    return std::string(std::istreambuf_iterator<char>(in), {});
}

static void sql(sqlite3* db, const char* text)
{
    char* error = nullptr;
    if (sqlite3_exec(db, text, nullptr, nullptr, &error) != SQLITE_OK) {
        fprintf(stderr, "%s: %s\n", text, error);
        exit(1);
    }
}

static int number(sqlite3* db, const char* text)
{
    sqlite3_stmt* s;
    assert(sqlite3_prepare_v2(db, text, -1, &s, nullptr) == SQLITE_OK);
    assert(sqlite3_step(s) == SQLITE_ROW);
    const int n = sqlite3_column_int(s, 0);
    sqlite3_finalize(s);
    return n;
}

int main(int, char** argv)
{
    char folder[] = "/tmp/cardXXXXXX";
    assert(mkdtemp(folder));
    chmod(folder, 0755);
    root = folder;
    int ends[2];
    assert(socketpair(AF_UNIX, SOCK_SEQPACKET, 0, ends) == 0);
    if (fork() == 0) {
        close(ends[0]);
        helper(ends[1]);
        _exit(0);
    }
    close(ends[1]);
    link_ = ends[0];
    assert(setgid(65534) == 0 && setuid(65534) == 0);

    const std::string a = root + "/a.wav";
    assert(open(a.c_str(), O_WRONLY | O_CREAT, 0644) < 0 && errno == EACCES);
    const CardBackend backend { granted, openFile, removeFile, renameFile, makeFolder };
    const int changed = cardInstall(backend, argv[1]);
    printf("redirected %d places\n", changed);
    assert(changed > 0);

    const int fd = open(a.c_str(), O_WRONLY | O_CREAT | O_EXCL, 0644);
    assert(fd >= 0 && write(fd, "abc", 3) == 3 && close(fd) == 0);
    assert(contents(a) == "abc");
    assert(open(a.c_str(), O_WRONLY | O_CREAT | O_EXCL, 0644) < 0 && errno == EEXIST);
    assert(open((root + "/none").c_str(), O_WRONLY) < 0 && errno == ENOENT);
    FILE* f = fopen(a.c_str(), "ab");
    assert(f && fputs("def", f) >= 0 && fclose(f) == 0 && contents(a) == "abcdef");
    assert(access(a.c_str(), W_OK) == 0);
    {
        std::ofstream out(root + "/stream.txt");     // the C++ library, not this program, opens it
        out << "stream";
    }
    assert(contents(root + "/stream.txt") == "stream");
    assert(mkdir((root + "/sub").c_str(), 0755) == 0);
    assert(rename(a.c_str(), (root + "/sub/b.wav").c_str()) == 0 && contents(root + "/sub/b.wav") == "abcdef");
    assert(rmdir((root + "/sub").c_str()) != 0 && errno == ENOTEMPTY);
    assert(unlink((root + "/sub/b.wav").c_str()) == 0 && rmdir((root + "/sub").c_str()) == 0);
    assert(remove((root + "/stream.txt").c_str()) == 0);
    // a temporary file, made inside the C library (label export does this)
    std::string pattern = root + "/labels.txtXXXXXX";
    const int temporary = mkstemp(&pattern[0]);
    assert(temporary >= 0 && write(temporary, "l", 1) == 1 && close(temporary) == 0);
    assert(contents(pattern) == "l" && chmod(pattern.c_str(), 0600) == 0);
    // relative to an open folder
    const int above = open(root.c_str(), O_RDONLY | O_DIRECTORY);
    assert(unlinkat(above, pattern.c_str() + root.size() + 1, 0) == 0);
    close(above);
    assert(access(pattern.c_str(), F_OK) != 0);
    // a library loaded later, as FFmpeg is
    void* late = dlopen(argv[2], RTLD_NOW);
    assert(late);
    const auto lateWrite = reinterpret_cast<int (*)(const char*)>(dlsym(late, "lateWrite"));
    assert(lateWrite);
    assert(lateWrite((root + "/late").c_str()) == 0);
    assert(contents(root + "/late") == "late" && unlink((root + "/late").c_str()) == 0);
    puts("ok: files");

    // a project database, set up as Audacity does it
    const std::string project = root + "/p.aup4";
    sqlite3* db;
    assert(sqlite3_open(project.c_str(), &db) == SQLITE_OK);
    sql(db, "PRAGMA locking_mode=SHARED; PRAGMA synchronous=NORMAL; PRAGMA journal_mode=WAL; PRAGMA wal_autocheckpoint=0;");
    sql(db, "CREATE TABLE t(x); INSERT INTO t VALUES (1),(2),(3);");
    sqlite3* other;
    assert(sqlite3_open(project.c_str(), &other) == SQLITE_OK);
    assert(number(other, "SELECT sum(x) FROM t") == 6);
    sqlite3_close(other);
    sql(db, "PRAGMA wal_checkpoint(TRUNCATE); INSERT INTO t VALUES (4); VACUUM;");
    assert(sqlite3_close(db) == SQLITE_OK);
    assert(access((project + "-wal").c_str(), F_OK) != 0);
    assert(sqlite3_open(project.c_str(), &db) == SQLITE_OK);
    assert(number(db, "SELECT sum(x) FROM t") == 10);
    sql(db, "PRAGMA journal_mode=DELETE; BEGIN; INSERT INTO t VALUES (5); ROLLBACK;");
    sqlite3_close(db);
    assert(unlink(project.c_str()) == 0);
    puts("ok: project database");

    close(link_);
    wait(nullptr);
    return 0;
}
