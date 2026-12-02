#include <jni.h>
#include "embedded.h"
#include "warp_dpi_arguments.h"
#include <stdlib.h>
#include <string.h>

static int with_args(JNIEnv *env, jobjectArray array, int start) {
    if (!array) return -1;
    jsize count = (*env)->GetArrayLength(env, array);
    if (count > WARP_DPI_MAX_ARGS) return -1;
    char *tokens[WARP_DPI_MAX_ARGS] = {0};
    size_t total = 0;
    int result = -1;
    for (int i = 0; i < count; ++i) {
        jstring item = (jstring)(*env)->GetObjectArrayElement(env, array, i);
        if (!item) goto done;
        jsize len = (*env)->GetStringUTFLength(env, item);
        if (len <= 0 || len > WARP_DPI_MAX_TOKEN || (total += len + 1) > WARP_DPI_MAX_BYTES) {
            (*env)->DeleteLocalRef(env, item);
            goto done;
        }
        const char *utf = (*env)->GetStringUTFChars(env, item, NULL);
        if (utf) {
            tokens[i] = malloc((size_t)len + 1);
            if (tokens[i]) memcpy(tokens[i], utf, (size_t)len + 1);
            (*env)->ReleaseStringUTFChars(env, item, utf);
        }
        (*env)->DeleteLocalRef(env, item);
        if (!tokens[i]) goto done;
    }
    result = start == 2 ? ciadpi_validate(count, tokens) :
        start ? ciadpi_start_args(count, tokens) : ciadpi_supports(count, tokens);
done:
    for (int i = 0; i < count; ++i) free(tokens[i]);
    return result;
}

JNIEXPORT jint JNICALL Java_com_niefigger_wptoolkit_generator_warp_WindowsCiadpiDll_nativeStart
  (JNIEnv *env, jclass cls, jobjectArray args) {
    (void)cls;
    return with_args(env, args, 1);
}

JNIEXPORT jboolean JNICALL Java_com_niefigger_wptoolkit_generator_warp_WindowsCiadpiDll_nativeSupports
  (JNIEnv *env, jclass cls, jobjectArray args) {
    (void)cls;
    return with_args(env, args, 0) == 1 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL Java_com_niefigger_wptoolkit_generator_warp_WindowsCiadpiDll_nativeValidate
  (JNIEnv *env, jclass cls, jobjectArray args) {
    (void)cls;
    return with_args(env, args, 2);
}

JNIEXPORT jint JNICALL Java_com_niefigger_wptoolkit_generator_warp_WindowsCiadpiDll_nativeStop
  (JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return ciadpi_stop();
}

JNIEXPORT jboolean JNICALL Java_com_niefigger_wptoolkit_generator_warp_WindowsCiadpiDll_nativeRunning
  (JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return ciadpi_running() ? JNI_TRUE : JNI_FALSE;
}
