// What the calls from Kotlin share: errors, arrays, buffers.
#pragma once

#include "crew.h"

static void raise(JNIEnv* env) {
    try {
        throw;
    } catch (const std::bad_alloc&) {
        env->ThrowNew(env->FindClass("java/lang/OutOfMemoryError"), "Not enough memory for this photo");
    } catch (const std::exception& e) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
    }
}

struct FloatArg {
    JNIEnv* env;
    jfloatArray array;
    jfloat* p;
    jint mode;
    FloatArg(JNIEnv* env, jfloatArray a, bool write = false) : env(env), array(a), p(a ? env->GetFloatArrayElements(a, nullptr) : nullptr), mode(write ? 0 : JNI_ABORT) {
        if (a && !p) throw std::bad_alloc();
    }
    ~FloatArg() { if (p) env->ReleaseFloatArrayElements(array, p, mode); }
};

struct IntArg {
    JNIEnv* env;
    jintArray array;
    jint* p;
    jint mode;
    IntArg(JNIEnv* env, jintArray a, bool write = false) : env(env), array(a), p(env->GetIntArrayElements(a, nullptr)), mode(write ? 0 : JNI_ABORT) {
        if (!p) throw std::bad_alloc();
    }
    ~IntArg() { env->ReleaseIntArrayElements(array, p, mode); }
};

// Held only for one short band of rows
struct Pinned {
    JNIEnv* env;
    jarray array;
    void* p;
    jint mode;
    Pinned(JNIEnv* env, jarray a, bool write = false) : env(env), array(a), p(env->GetPrimitiveArrayCritical(a, nullptr)), mode(write ? 0 : JNI_ABORT) {}
    ~Pinned() { if (p) env->ReleasePrimitiveArrayCritical(array, p, mode); }
};

static bool bufferFlag(JNIEnv* env, jobject buf, const char* name) {
    jclass type = env->GetObjectClass(buf);
    jmethodID method = env->GetMethodID(type, name, "()Z");
    const bool value = method && env->CallBooleanMethod(buf, method);
    env->DeleteLocalRef(type);
    return value;
}

static jint bufferInt(JNIEnv* env, jobject buf, const char* name) {
    jclass type = env->GetObjectClass(buf);
    jmethodID method = env->GetMethodID(type, name, "()I");
    const jint value = method ? env->CallIntMethod(buf, method) : 0;
    env->DeleteLocalRef(type);
    return value;
}

/** Address of a direct ByteBuffer that holds at least [bytes]. GetDirectBufferAddress does not copy and does not pin the Java heap. */
static void* direct(JNIEnv* env, jobject buf, jlong bytes, const char* tooSmall, bool write = false) {
    if (!buf) throw std::runtime_error(tooSmall);
    if (!bufferFlag(env, buf, "isDirect")) throw std::runtime_error(tooSmall);
    if (bufferInt(env, buf, "position") != 0) throw std::runtime_error(tooSmall);
    if (write && bufferFlag(env, buf, "isReadOnly")) throw std::runtime_error(tooSmall);
    void* p = env->GetDirectBufferAddress(buf);
    if (!p || env->GetDirectBufferCapacity(buf) < bytes) throw std::runtime_error(tooSmall);
    return p;
}
