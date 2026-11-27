#include <jni.h>
#include <stdlib.h>
#include <time.h>

#ifdef EXTERA_HOOK_EMBEDDED
#include "exterahook.h"
#endif

int registerNativeTgNetFunctions(JavaVM *vm, JNIEnv *env);
int videoOnJNILoad(JavaVM *vm, JNIEnv *env);
int tgvoipOnJNILoad(JavaVM *vm, JNIEnv *env);
int ffmpegOnJNILoad(JavaVM *vm, JNIEnv *env);

jint JNI_OnLoad(JavaVM *vm, void *reserved) {
    JNIEnv *env = 0;
    srand(time(NULL));

    if ((*vm)->GetEnv(vm, (void **) &env, JNI_VERSION_1_6) != JNI_OK) {
        return -1;
    }

#ifdef EXTERA_HOOK_EMBEDDED
    if (ExteraHookJniOnLoad(vm) != JNI_VERSION_1_6) {
        return -1;
    }
#endif

    if (videoOnJNILoad(vm, env) != JNI_TRUE) {
        return -1;
    }

    if (registerNativeTgNetFunctions(vm, env) != JNI_TRUE) {
        return -1;
    }

    if (ffmpegOnJNILoad(vm, env) != JNI_TRUE) {
        return -1;
    }

    tgvoipOnJNILoad(vm, env);

    return JNI_VERSION_1_6;
}

void JNI_OnUnload(JavaVM *vm, void *reserved) {
#ifdef EXTERA_HOOK_EMBEDDED
    ExteraHookJniOnUnload(vm);
#endif
}
