#include <jni.h>
#include "embedded.h"

JNIEXPORT jint JNICALL Java_io_nekohasekai_sagernet_generator_warp_WindowsCiadpiDll_nativeStart
  (JNIEnv *env, jclass cls, jint mode) {
    (void)env; (void)cls;
    return ciadpi_start(mode);
}

JNIEXPORT jint JNICALL Java_io_nekohasekai_sagernet_generator_warp_WindowsCiadpiDll_nativeStop
  (JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return ciadpi_stop();
}

JNIEXPORT jboolean JNICALL Java_io_nekohasekai_sagernet_generator_warp_WindowsCiadpiDll_nativeRunning
  (JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return ciadpi_running() ? JNI_TRUE : JNI_FALSE;
}
