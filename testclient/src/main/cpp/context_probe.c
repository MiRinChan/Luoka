#include <jni.h>
#include <unistd.h>

JNIEXPORT jint JNICALL
Java_io_github_libreluoka_testclient_DemoUserService_nativePid(JNIEnv *env, jclass type) {
    (void) env;
    (void) type;
    return getpid();
}
