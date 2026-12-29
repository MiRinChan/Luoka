#include <jni.h>
#include <sys/system_properties.h>

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_libreluoka_naruru_SystemEnvironment_nativeGetProp(
        JNIEnv* env, jclass, jstring name) {
    if (!name) return env->NewStringUTF("");
    const char* key = env->GetStringUTFChars(name, nullptr);
    if (!key) return env->NewStringUTF("");
    char value[PROP_VALUE_MAX] = {0};
    __system_property_get(key, value);
    env->ReleaseStringUTFChars(name, key);
    return env->NewStringUTF(value);
}
