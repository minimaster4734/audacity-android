/*
 * Connects the redirection in cardaccess.cpp to CardFiles.java.
 */
#include "cardaccess.h"

#include <dlfcn.h>
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <sys/system_properties.h>

#include <string>

#include <QJniEnvironment>
#include <QJniObject>

namespace {
jclass files;

// Ask Java, from whichever thread Audacity is writing on
int ask(const char* method, const char* first, const char* second = nullptr, int flag = -1)
{
    QJniEnvironment env;
    const auto bytes = [&env](const char* text) {
        const jsize length = static_cast<jsize>(strlen(text));
        jbyteArray array = env->NewByteArray(length);
        if (array) {
            env->SetByteArrayRegion(array, 0, length, reinterpret_cast<const jbyte*>(text));
        }
        return array;
    };
    const char* signature = second ? "([B[B)I" : flag >= 0 ? "([BZ)I" : "([B)I";
    const jmethodID id = env->GetStaticMethodID(files, method, signature);
    jbyteArray a = bytes(first);
    jbyteArray b = second ? bytes(second) : nullptr;
    int result = -1;
    if (id && a) {
        result = second ? env->CallStaticIntMethod(files, id, a, b)
                 : flag >= 0 ? env->CallStaticIntMethod(files, id, a, static_cast<jboolean>(flag))
                 : env->CallStaticIntMethod(files, id, a);
    }
    if (env.checkAndClearExceptions()) {
        result = -1;
    }
    env->DeleteLocalRef(a);
    if (b) {
        env->DeleteLocalRef(b);
    }
    return result;
}

bool onCard(const char* path)
{
    return strncmp(path, "/storage/", 9) == 0 && strncmp(path, "/storage/emulated/", 18) != 0;
}

int granted(const char* path)
{
    return onCard(path) && ask("granted", path) == 1;
}

int openFile(const char* path, int truncate)
{
    return ask("openFile", path, nullptr, truncate);
}

int removeFile(const char* path)
{
    return ask("removeFile", path);
}

int renameFile(const char* from, const char* to)
{
    return ask("renameFile", from, to);
}

int makeFolder(const char* path)
{
    return ask("makeFolder", path);
}
}

void installCardAccess()
{
    char version[PROP_VALUE_MAX] = "";
    __system_property_get("ro.build.version.sdk", version);
    if (atoi(version) >= 30) {
        return;   // "All files access" covers cards there
    }
    QJniEnvironment env;
    files = env.findClass("org/audacityport/android/CardFiles");
    Dl_info own;
    if (!files || !dladdr(reinterpret_cast<const void*>(&installCardAccess), &own) || !own.dli_fname) {
        return;
    }
    files = static_cast<jclass>(env->NewGlobalRef(files));
    // only the app's own libraries: ours, Qt, FFmpeg and the C++ library
    std::string folder = own.dli_fname;
    folder.erase(folder.rfind('/') + 1);
    cardInstall({ granted, openFile, removeFile, renameFile, makeFolder }, folder.c_str());
}
