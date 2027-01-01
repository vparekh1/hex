#include <jni.h>
#include <asm/hwcap.h>
#include <sys/auxv.h>

// This probe must itself be compiled for baseline ARM64. Only load the
// specialized ggml library if the OS exposes every required instruction.
extern "C" JNIEXPORT jboolean JNICALL
Java_ly_anoma_hex_speech_S1Native_supportsDotProduct(JNIEnv *, jobject) {
    constexpr unsigned long required = HWCAP_ASIMDDP | HWCAP_FPHP | HWCAP_ASIMDHP;
    return (getauxval(AT_HWCAP) & required) == required;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_ly_anoma_hex_speech_S1Native_supportsI8mm(JNIEnv *, jobject) {
    return (getauxval(AT_HWCAP2) & HWCAP2_I8MM) != 0;
}
