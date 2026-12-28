#include "pocketpy_engine.hpp"
#include <jni.h>
#include <stdexcept>

namespace naruru {
namespace {
struct Bridge {
    JNIEnv* env;
    jobject self;
    jobject callback;
    jclass type = env->GetObjectClass(self);
    jclass listener = env->GetObjectClass(callback);

    void check() const {
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            throw std::runtime_error("Script callback failed");
        }
    }

    jmethodID method(jclass cls, const char* name, const char* signature) const {
        auto id = env->GetMethodID(cls, name, signature);
        check();
        return id;
    }

    jmethodID encode = method(type, "encode", "(Ljava/lang/String;)[B");
    jmethodID decode = method(type, "decode", "([B)Ljava/lang/String;");
    jmethodID rpc = method(listener, "onRpc", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
    jmethodID cancel = method(listener, "isCancelled", "()Z");

    std::string read(jobject value) const {
        auto bytes = static_cast<jbyteArray>(env->CallObjectMethod(self, encode, value));
        check();
        auto size = env->GetArrayLength(bytes);
        std::string result(size, 0);
        env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<jbyte*>(result.data()));
        check();
        env->DeleteLocalRef(bytes);
        return result;
    }

    jobject write(const std::string& value) const {
        auto bytes = env->NewByteArray(value.size());
        check();
        env->SetByteArrayRegion(bytes, 0, value.size(), reinterpret_cast<const jbyte*>(value.data()));
        check();
        auto result = env->CallObjectMethod(self, decode, bytes);
        check();
        env->DeleteLocalRef(bytes);
        return result;
    }

    std::string call(const std::string& name, const std::string& payload) const {
        if (env->PushLocalFrame(8) < 0) check();
        try {
            auto response = env->CallObjectMethod(callback, rpc, write(name), write(payload));
            check();
            auto result = read(response);
            env->PopLocalFrame(nullptr);
            return result;
        } catch (...) {
            env->PopLocalFrame(nullptr);
            throw;
        }
    }

    bool cancelled() const {
        auto result = env->CallBooleanMethod(callback, cancel);
        if (!env->ExceptionCheck()) return result;
        env->ExceptionClear();
        return true;
    }
};
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_io_github_libreluoka_naruru_scripts_PocketPyBridge_nativeRunHook(
        JNIEnv* env, jobject self, jstring dir, jstring entry, jstring hook, jstring context,
        jobject callback) {
    try {
        Bridge bridge{env, self, callback};
        auto result = libreluoka::scripting::run_hook(
            bridge.read(dir), bridge.read(entry), bridge.read(hook), bridge.read(context),
            {[&](const auto& name, const auto& payload) { return bridge.call(name, payload); },
             [&] { return bridge.cancelled(); }});
        auto array = env->NewObjectArray(3, env->FindClass("java/lang/String"), nullptr);
        bridge.check();
        int i = 0;
        for (const auto& value : {std::string(result.ok ? "1" : "0"), result.error, result.stdout_text}) {
            env->SetObjectArrayElement(array, i++, bridge.write(value));
            bridge.check();
        }
        return array;
    } catch (...) {
        if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/RuntimeException"), "Script bridge failed");
        return nullptr;
    }
}
}
