#include <jni.h>
#include <cstdint>
#include <cstring>
#include "tinyasr.h"

static void fail(JNIEnv* env, const char* message) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message);
}
static jbyteArray result(JNIEnv* env, const char* json) {
    if (!json) json = "[]";
    const auto length = static_cast<jsize>(std::strlen(json));
    auto bytes = env->NewByteArray(length);
    if (bytes) env->SetByteArrayRegion(bytes, 0, length, reinterpret_cast<const jbyte*>(json));
    return bytes;
}
extern "C" JNIEXPORT jlong JNICALL
Java_ru_rubirds_app_voice_TinyAsrNative_load(JNIEnv* env, jobject, jstring model, jstring vad) {
    if (tinyasr_version() != 10) { fail(env, "Unsupported TinyASR API"); return 0; }
    const char* modelPath = env->GetStringUTFChars(model, nullptr);
    if (!modelPath) return 0;
    const char* vadPath = env->GetStringUTFChars(vad, nullptr);
    if (!vadPath) { env->ReleaseStringUTFChars(model, modelPath); return 0; }
    char error[512] = "TinyASR model initialization failed";
    auto* handle = tinyasr_load_file(modelPath, vadPath, error, sizeof(error));
    env->ReleaseStringUTFChars(vad, vadPath);
    env->ReleaseStringUTFChars(model, modelPath);
    if (!handle) fail(env, error);
    return reinterpret_cast<jlong>(handle);
}
extern "C" JNIEXPORT jlong JNICALL
Java_ru_rubirds_app_voice_TinyAsrNative_open(JNIEnv* env, jobject, jlong model) {
    char error[512] = "TinyASR session initialization failed";
    auto* session = tinyasr_session_new(reinterpret_cast<tinyasr_models*>(model), "ru", nullptr, 4, 0,
        error, sizeof(error));
    if (!session) fail(env, error);
    return reinterpret_cast<jlong>(session);
}
extern "C" JNIEXPORT jbyteArray JNICALL
Java_ru_rubirds_app_voice_TinyAsrNative_push(JNIEnv* env, jobject, jlong address, jshortArray pcm, jint size) {
    if (size < 0 || size > 4096 || size > env->GetArrayLength(pcm)) {
        fail(env, "Invalid PCM frame size");
        return nullptr;
    }
    jshort input[4096];
    float samples[4096];
    env->GetShortArrayRegion(pcm, 0, size, input);
    if (env->ExceptionCheck()) return nullptr;
    for (jint i = 0; i < size; ++i) samples[i] = input[i] * (1.0f / 32768.0f);
    return result(env, tinyasr_session_push(reinterpret_cast<tinyasr_session*>(address), samples, size));
}
extern "C" JNIEXPORT jbyteArray JNICALL
Java_ru_rubirds_app_voice_TinyAsrNative_finish(JNIEnv* env, jobject, jlong address) {
    return result(env, tinyasr_session_finish(reinterpret_cast<tinyasr_session*>(address)));
}
extern "C" JNIEXPORT void JNICALL
Java_ru_rubirds_app_voice_TinyAsrNative_closeSession(JNIEnv*, jobject, jlong address) {
    tinyasr_session_free(reinterpret_cast<tinyasr_session*>(address));
}
extern "C" JNIEXPORT void JNICALL
Java_ru_rubirds_app_voice_TinyAsrNative_closeModel(JNIEnv*, jobject, jlong address) {
    tinyasr_free(reinterpret_cast<tinyasr_models*>(address));
}

