#include <jni.h>
#include <string>
#include <atomic>
#include <android/log.h>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "LocalAI_Native", __VA_ARGS__)

namespace {
    std::atomic<bool> g_stop_requested{false};
    int g_threads = 4;
    int g_max_tokens = 220;
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_example_localai_NativeEngine_loadModel(
        JNIEnv* env,
        jobject /* thiz */,
        jstring modelPath,
        jint threads) {
    const char* path = env->GetStringUTFChars(modelPath, nullptr);
    g_threads = (threads > 0) ? threads : 4;
    g_stop_requested.store(false);
    LOGI("loadModel path=%s threads=%d", path ? path : "", g_threads);
    if (path) env->ReleaseStringUTFChars(modelPath, path);
    return JNI_TRUE;
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_example_localai_NativeEngine_generateReply(
        JNIEnv* env,
        jobject /* thiz */,
        jstring prompt,
        jstring imagePath,
        jint threads,
        jint maxTokens) {
    const char* p = env->GetStringUTFChars(prompt, nullptr);
    const char* img = imagePath ? env->GetStringUTFChars(imagePath, nullptr) : nullptr;
    g_threads = (threads > 0) ? threads : g_threads;
    g_max_tokens = (maxTokens > 0) ? maxTokens : g_max_tokens;
    g_stop_requested.store(false);

    std::string out = "Native engine ready (threads=" + std::to_string(g_threads) +
                      ", maxTokens=" + std::to_string(g_max_tokens) + "). ";
    if (img && img[0] != '\0') {
        out += "Image received. ";
    }
    if (g_stop_requested.load()) {
        out = "Stopped.";
    } else if (p) {
        out += "Prompt: " + std::string(p);
    }

    if (p) env->ReleaseStringUTFChars(prompt, p);
    if (img) env->ReleaseStringUTFChars(imagePath, img);
    return env->NewStringUTF(out.c_str());
}

extern "C"
JNIEXPORT void JNICALL
Java_com_example_localai_NativeEngine_stopGeneration(
        JNIEnv* /* env */,
        jobject /* thiz */) {
    g_stop_requested.store(true);
    LOGI("stopGeneration requested");
}

extern "C"
JNIEXPORT void JNICALL
Java_com_example_localai_NativeEngine_unloadModel(
        JNIEnv* /* env */,
        jobject /* thiz */) {
    g_stop_requested.store(true);
    LOGI("unloadModel called");
}
