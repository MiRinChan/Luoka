// LibreLuoka hybrid server JNI bridge.
//
// Registers the native POSIX helpers required by ProcessGroup and RishPty via
// JNI_OnLoad + RegisterNatives so package or signature mismatches fail at library
// load time rather than lazily on first call.

#include <android/log.h>
#include <cerrno>
#include <csignal>
#include <cstring>
#include <exception>
#include <string>
#include <sys/ioctl.h>
#include <time.h>
#include <unistd.h>
#include <jni.h>

#include <libreluoka/pty.hpp>

namespace {

constexpr const char* kLogTag = "LibreLuokaServerJNI";

void JNICALL process_group_terminate(JNIEnv*, jclass, jint process_group) {
    if (process_group <= 0) return;
    const pid_t group = static_cast<pid_t>(process_group);
    if (kill(-group, SIGTERM) != 0 && errno == ESRCH) return;

    const struct timespec pause = {0, 10 * 1000 * 1000};
    for (int attempt = 0; attempt < 100; ++attempt) {
        if (kill(-group, 0) != 0 && errno == ESRCH) return;
        nanosleep(&pause, nullptr);
    }
    kill(-group, SIGKILL);
}

jstring JNICALL rish_pty_create(JNIEnv* env, jclass, jintArray master_fd) {
    if (master_fd == nullptr || env->GetArrayLength(master_fd) != 1) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"),
                      "master fd array must have length one");
        return nullptr;
    }
    try {
        libreluoka::Pty pty;
        const std::string path = pty.slave_path();
        const jint value = pty.release_master();
        env->SetIntArrayRegion(master_fd, 0, 1, &value);
        if (env->ExceptionCheck()) {
            close(value);
            return nullptr;
        }
        jstring result = env->NewStringUTF(path.c_str());
        if (result == nullptr) close(value);
        return result;
    } catch (const std::exception& error) {
        env->ThrowNew(env->FindClass("java/io/IOException"), error.what());
        return nullptr;
    }
}

void JNICALL rish_pty_resize(JNIEnv* env, jclass, jint master_fd, jlong packed_size) {
    struct winsize size {};
    static_assert(sizeof(size) == sizeof(packed_size));
    std::memcpy(&size, &packed_size, sizeof(size));
    if (ioctl(master_fd, TIOCSWINSZ, &size) != 0) {
        env->ThrowNew(env->FindClass("java/io/IOException"), std::strerror(errno));
    }
}

bool register_class_natives(JNIEnv* env, const char* class_name,
                            const JNINativeMethod* methods, jint count) {
    jclass clazz = env->FindClass(class_name);
    if (clazz == nullptr) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "FindClass failed: %s", class_name);
        return false;
    }
    const jint status = env->RegisterNatives(clazz, methods, count);
    env->DeleteLocalRef(clazz);
    if (status != JNI_OK) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "RegisterNatives failed: %s", class_name);
        return false;
    }
    return true;
}

}  // namespace

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK || env == nullptr) {
        return JNI_ERR;
    }

    static const JNINativeMethod kProcessGroupMethods[] = {
        {"nativelyTerminateProcessGroup", "(I)V",
         reinterpret_cast<void*>(&process_group_terminate)},
    };
    static const JNINativeMethod kRishPtyMethods[] = {
        {"nativelyCreate", "([I)Ljava/lang/String;", reinterpret_cast<void*>(&rish_pty_create)},
        {"nativelyResize", "(IJ)V", reinterpret_cast<void*>(&rish_pty_resize)},
    };

    if (!register_class_natives(env, "io/github/libreluoka/server/ProcessGroup",
                                kProcessGroupMethods, 1) ||
        !register_class_natives(env, "io/github/libreluoka/server/RishPty",
                                kRishPtyMethods, 2)) {
        return JNI_ERR;
    }
    return JNI_VERSION_1_6;
}
