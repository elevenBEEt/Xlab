// The heavy image math. It does the same as the Kotlin named at the top of each file here, which stays as the readable reference
// that NativeTest compares this with.
//
// This is the only file that is compiled, and the others are parts of it: so the compiler sees everything at once, as it needs to
// for the inner loops. Here are the calls from Kotlin (JNI). NativePairs.kt lists each of them with its twin.
#include "crew.h"
#include "simd.h"
#include "align.h"
#include "merge.h"
#include "tone.h"
#include "denoise.h"
#include "develop.h"
#include "render.h"
#include "jpeg.h"
#include "light.h"
#include "java.h"

extern "C" JNIEXPORT jfloat JNICALL Java_com_xlab_core_NativeImage_merge(
    JNIEnv* env, jclass, jobjectArray buffers, jint stride, jint width, jint height, jfloatArray black, jfloat white, jfloat noiseS, jfloat noiseO,
    jint reference, jobject sum, jobject weight, jfloatArray light, jfloatArray whiteLight,
    jobject pattern, jint patternStride, jintArray amounts) {
    try {
        PoolUser user;
        FloatArg each(env, light);
        std::vector<Frame> frames;
        for (int i = 0; i < env->GetArrayLength(buffers); i++) {
            jobject b = env->GetObjectArrayElement(buffers, i);
            auto* p = (const uint8_t*)env->GetDirectBufferAddress(b);
            if (!p || env->GetDirectBufferCapacity(b) < (jlong)stride * (height - 1) + width * 2) throw std::runtime_error("A RAW frame is too small");
            frames.push_back({p, stride});
            if (each.p) frames.back() = {p, stride, each.p[3 * i], each.p[3 * i + 1], each.p[3 * i + 2]};
            env->DeleteLocalRef(b);
        }
        const int8_t* offsets = pattern ? (const int8_t*)env->GetDirectBufferAddress(pattern) : nullptr;
        if (offsets) {
            if (env->GetDirectBufferCapacity(pattern) < (jlong)patternStride * (height - 1) + width) throw std::runtime_error("The sensor's pattern is too small");
            IntArg much(env, amounts);
            for (int i = 0; i < (int)frames.size(); i++) {
                frames[i].index = i;
                frames[i].amount = much.p[i];
            }
        }
        FloatArg k(env, black), l(env, whiteLight);
        auto* s = (float*)direct(env, sum, (jlong)width * height * 4, "The merged picture is too small", true);
        auto* w = (float*)direct(env, weight, (jlong)(width / 2) * (height / 2) * 4, "The weights are too small", true);
        Merge m;
        for (int i = 0; i < 4; i++) m.whiteLight[i] = l.p[i];
        // where all colors fill up at the same light, a blown out pixel has no tint to get rid of
        m.tints = clamp((1 - min(min(l.p[0], l.p[1]), min(l.p[2], l.p[3])) / max(max(l.p[0], l.p[1]), max(l.p[2], l.p[3])) - 0.05f) * 10, 0, 1);
        m.width = width;
        m.height = height;
        for (int i = 0; i < 4; i++) m.black[i] = k.p[i];
        m.white = white;
        m.noiseS = noiseS;
        m.noiseO = noiseO;
        m.sum = s;
        m.weight = w;
        m.bracketed = each.p != nullptr;
        m.pattern = offsets;
        m.patternStride = patternStride;
        m.run(frames, reference);
        const int blocks = (width / 2) * (height / 2);
        double all = 0;
        for (int i = 0; i < blocks; i++) all += w[i];
        return (jfloat)(all / blocks);
    } catch (...) {
        raise(env);
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_xlab_core_NativeImage_develop(
    JNIEnv* env, jclass, jobject image, jint width, jint height, jfloat frames, jobject weights, jintArray cfa, jintArray plane, jfloatArray wb,
    jfloatArray matrix, jfloat noiseS, jfloat noiseO, jint mapColumns, jint mapRows, jfloatArray map, jfloatArray params, jobject out) {
    try {
        PoolUser user;
        FloatArg w(env, wb), mx(env, matrix), mp(env, map), pr(env, params);
        IntArg c(env, cfa), pl(env, plane);
        Develop d;
        d.w = width;
        d.h = height;
        d.image = (const float*)direct(env, image, (jlong)width * height * 4, "The merged picture is too small");
        d.weights = weights ? (const float*)direct(env, weights, (jlong)(width / 2) * (height / 2) * 4, "The weights are too small") : nullptr;
        d.frames = frames;
        for (int i = 0; i < 4; i++) {
            d.cfa[i] = c.p[i];
            d.plane[i] = pl.p[i];
            d.wb[i] = w.p[i];
        }
        for (int i = 0; i < 9; i++) d.matrix[i] = mx.p[i];
        d.noiseS = noiseS;
        d.noiseO = noiseO;
        d.mapColumns = mapColumns;
        d.mapRows = mapRows;
        d.map = mp.p;
        d.gain = pr.p[0];
        d.localTone = pr.p[1];
        d.denoise = pr.p[2];
        d.contrast = pr.p[3];
        d.automatic = pr.p[4];
        d.spotX = pr.p[6];
        d.spotY = pr.p[7];
        d.asked = pr.p[5];
        d.fixed = pr.p[8] > 0;
        d.dim = d.fixed ? 0 : pr.p[13];
        d.measured = pr.p[14];
        d.rotation = (int)pr.p[15];
        d.counted = pr.p[16];
        d.warm = pr.p[17];
        d.forShade = pr.p[18];
        for (int i = 0; i < 4; i++) d.face[i] = pr.p[9 + i];
        d.out = (int32_t*)direct(env, out, (jlong)width * height * 4, "The developed picture is too small", true);
        d.run();
    } catch (...) {
        raise(env);
    }
}

static void lightBounds(jint srcW, jint srcH, jint frameX, jint frameY, jint frameW, jint frameH) {
    if (srcW <= 0 || srcH <= 0 || frameW <= 0 || frameH <= 0) throw std::runtime_error("The picture or the frame is empty");
    if (frameX < 0 || frameY < 0 || (int64_t)frameX + frameW > srcW || (int64_t)frameY + frameH > srcH)
        throw std::runtime_error("The frame lies outside the picture");
}

static jfloatArray lightMapOf(JNIEnv* env, const int32_t* src, jint srcW, jint frameX, jint frameY, jint frameW, jint frameH, jfloat glow, jfloat leak, jint seed) {
    PoolUser user;
    const int cell = lightCell(frameW, frameH);
    const int w = (frameW + cell - 1) / cell, h = (frameH + cell - 1) / cell;
    Floats map;
    if (glow <= 0) {
        map = lightFor(nullptr, srcW, frameX, frameY, frameW, frameH, glow, leak, seed);
    } else {
        map = lightFromSpots(lightSpots(src, srcW, frameX, frameY, frameW, frameH, cell, w, h), w, h, glow, leak, seed);
    }
    if (map.empty()) return nullptr;
    jfloatArray out = env->NewFloatArray((jsize)map.size());
    if (!out) return nullptr;
    env->SetFloatArrayRegion(out, 0, (jsize)map.size(), map.data());
    return out;
}

/** As lightFor() in Light.kt. Null when there is nothing to add. */
extern "C" JNIEXPORT jfloatArray JNICALL Java_com_xlab_core_NativeImage_lightFor(
    JNIEnv* env, jclass, jintArray source, jint srcW, jint srcH, jint frameX, jint frameY, jint frameW, jint frameH, jfloat glow, jfloat leak, jint seed) {
    try {
        if (!source) throw std::runtime_error("The picture is missing");
        lightBounds(srcW, srcH, frameX, frameY, frameW, frameH);
        if ((int64_t)srcW * srcH > env->GetArrayLength(source)) throw std::runtime_error("The picture is too small");
        PoolUser user;
        const int cell = lightCell(frameW, frameH);
        const int w = (frameW + cell - 1) / cell, h = (frameH + cell - 1) / cell;
        Floats map;
        if (glow <= 0) {
            map = lightFor(nullptr, srcW, frameX, frameY, frameW, frameH, glow, leak, seed);
        } else {
            Floats spots;
            {
                Pinned s(env, source);
                if (!s.p) throw std::bad_alloc();
                spots = lightSpots((const int32_t*)s.p, srcW, frameX, frameY, frameW, frameH, cell, w, h);
            }
            map = lightFromSpots(std::move(spots), w, h, glow, leak, seed);
        }
        if (map.empty()) return nullptr;
        jfloatArray out = env->NewFloatArray((jsize)map.size());
        if (!out) return nullptr;
        env->SetFloatArrayRegion(out, 0, (jsize)map.size(), map.data());
        return out;
    } catch (...) {
        raise(env);
        return nullptr;
    }
}

/** As lightFor(), with the packed picture already off the Java heap. */
extern "C" JNIEXPORT jfloatArray JNICALL Java_com_xlab_core_NativeImage_lightForDirect(
    JNIEnv* env, jclass, jobject source, jint srcW, jint srcH, jint frameX, jint frameY, jint frameW, jint frameH, jfloat glow, jfloat leak, jint seed) {
    try {
        lightBounds(srcW, srcH, frameX, frameY, frameW, frameH);
        auto* src = (const int32_t*)direct(env, source, (int64_t)srcW * srcH * 4, "The picture is too small");
        return lightMapOf(env, src, srcW, frameX, frameY, frameW, frameH, glow, leak, seed);
    } catch (...) {
        raise(env);
        return nullptr;
    }
}

static void drawRows(JNIEnv* env, const int32_t* source, jint srcW, jint srcH, jfloatArray table, jint tableSize, jint frameX, jint frameY, jint frameW, jint frameH,
    jfloat amount, jfloat cell, jfloat vignette, jfloat grain, jfloat rough, jint seed, jfloatArray light, jint lightW, jint lightH, jint lightCell,
    jint from, jint until, jintArray target) {
    const int numbers = env->GetArrayLength(table);
    Work lut(numbers + 1);
    env->GetFloatArrayRegion(table, 0, numbers, lut.data());
    Work rows((size_t)3 * frameW);
    FloatArg li(env, light);
    Pinned o(env, target, true);
    if (!source || !o.p) return;
    const Render r{source, srcW, srcH, tableSize, frameX, frameY, frameW, frameH, amount, cell, vignette, grain, rough, seed, lut.data(), Render::isPlain(lut.data(), tableSize), li.p, lightW, lightH, lightCell};
    Render::Lines lines(r);
    for (int row = from; row < until; row++) {
        r.row(row, lines, &rows[0], &rows[frameW], &rows[(size_t)2 * frameW]);
        auto* out = (uint32_t*)o.p + (size_t)(row - from) * frameW;
        auto level = [](float v) { return (uint32_t)(int32_t)(clamp(v, 0, 255) + 0.5f); };
        for (int x = 0; x < frameW; x++) out[x] = 0xff000000u | level(rows[x]) << 16 | level(rows[frameW + x]) << 8 | level(rows[(size_t)2 * frameW + x]);
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_xlab_core_NativeImage_renderRows(
    JNIEnv* env, jclass, jintArray source, jint srcW, jint srcH, jfloatArray table, jint tableSize, jint frameX, jint frameY, jint frameW, jint frameH,
    jfloat amount, jfloat cell, jfloat vignette, jfloat grain, jfloat rough, jint seed, jfloatArray light, jint lightW, jint lightH, jint lightCell,
    jint from, jint until, jintArray target) {
    try {
        Pinned s(env, source);
        drawRows(env, (const int32_t*)s.p, srcW, srcH, table, tableSize, frameX, frameY, frameW, frameH, amount, cell, vignette, grain, rough, seed, light, lightW, lightH, lightCell, from, until, target);
    } catch (...) {
        raise(env);
    }
}

/** As renderRows(), with the packed picture already off the Java heap. */
extern "C" JNIEXPORT void JNICALL Java_com_xlab_core_NativeImage_renderRowsDirect(
    JNIEnv* env, jclass, jobject source, jint srcW, jint srcH, jfloatArray table, jint tableSize, jint frameX, jint frameY, jint frameW, jint frameH,
    jfloat amount, jfloat cell, jfloat vignette, jfloat grain, jfloat rough, jint seed, jfloatArray light, jint lightW, jint lightH, jint lightCell,
    jint from, jint until, jintArray target) {
    try {
        auto* s = (const int32_t*)direct(env, source, (jlong)srcW * srcH * 4, "The picture to draw is too small");
        drawRows(env, s, srcW, srcH, table, tableSize, frameX, frameY, frameW, frameH, amount, cell, vignette, grain, rough, seed, light, lightW, lightH, lightCell, from, until, target);
    } catch (...) {
        raise(env);
    }
}

static jbyteArray jpegOf(JNIEnv* env, const int32_t* source, jint srcW, jint srcH, jfloatArray table, jint tableSize, jint frameX, jint frameY, jint frameW, jint frameH,
    jfloat amount, jfloat cell, jfloat vignette, jfloat grain, jfloat rough, jint seed, jfloatArray light, jint lightW, jint lightH, jint lightCell,
    jint border, jint borderLevel, jint quality) {
    PoolUser user;
    const int numbers = env->GetArrayLength(table);
    Work lut(numbers + 1);
    env->GetFloatArrayRegion(table, 0, numbers, lut.data());
    FloatArg li(env, light);
    const Render r{source, srcW, srcH, tableSize, frameX, frameY, frameW, frameH, amount, cell, vignette, grain, rough, seed, lut.data(), Render::isPlain(lut.data(), tableSize), li.p, lightW, lightH, lightCell, border, borderLevel};
    std::vector<uint8_t> header;
    const auto parts = Jpeg::encode(r, quality, header);
    size_t total = header.size();
    for (auto& part : parts) total += part.used;
    std::vector<uint8_t> bytes(total);
    memcpy(bytes.data(), header.data(), header.size());
    size_t at = header.size();
    for (auto& part : parts) {
        memcpy(bytes.data() + at, part.data.data(), part.used);
        at += part.used;
    }
    jbyteArray file = env->NewByteArray((jsize)total);
    if (!file) return nullptr;
    env->SetByteArrayRegion(file, 0, (jsize)total, (const jbyte*)bytes.data());
    return file;
}

/** The finished JPEG file, without any notes about the photo. */
extern "C" JNIEXPORT jbyteArray JNICALL Java_com_xlab_core_NativeImage_encode(
    JNIEnv* env, jclass, jintArray source, jint srcW, jint srcH, jfloatArray table, jint tableSize, jint frameX, jint frameY, jint frameW, jint frameH,
    jfloat amount, jfloat cell, jfloat vignette, jfloat grain, jfloat rough, jint seed, jfloatArray light, jint lightW, jint lightH, jint lightCell,
    jint border, jint borderLevel, jint quality) {
    try {
        IntArg s(env, source);
        return jpegOf(env, s.p, srcW, srcH, table, tableSize, frameX, frameY, frameW, frameH, amount, cell, vignette, grain, rough, seed, light, lightW, lightH, lightCell, border, borderLevel, quality);
    } catch (...) {
        raise(env);
        return nullptr;
    }
}

/** As encode(), with the packed picture already off the Java heap. */
extern "C" JNIEXPORT jbyteArray JNICALL Java_com_xlab_core_NativeImage_encodeDirect(
    JNIEnv* env, jclass, jobject source, jint srcW, jint srcH, jfloatArray table, jint tableSize, jint frameX, jint frameY, jint frameW, jint frameH,
    jfloat amount, jfloat cell, jfloat vignette, jfloat grain, jfloat rough, jint seed, jfloatArray light, jint lightW, jint lightH, jint lightCell,
    jint border, jint borderLevel, jint quality) {
    try {
        auto* s = (const int32_t*)direct(env, source, (jlong)srcW * srcH * 4, "The picture to write is too small");
        return jpegOf(env, s, srcW, srcH, table, tableSize, frameX, frameY, frameW, frameH, amount, cell, vignette, grain, rough, seed, light, lightW, lightH, lightCell, border, borderLevel, quality);
    } catch (...) {
        raise(env);
        return nullptr;
    }
}

/** As slanted() in Turn.kt. */
extern "C" JNIEXPORT void JNICALL Java_com_xlab_core_NativeImage_slant(
    JNIEnv* env, jclass, jintArray source, jint srcW, jint srcH, jfloat c, jfloat s, jintArray target, jint width, jint height) {
    typedef float V4 __attribute__((vector_size(16)));
    typedef int32_t I4 __attribute__((vector_size(16)));
    try {
        PoolUser user;
        IntArg in(env, source), out(env, target, true);
        const int32_t* p = in.p;
        auto weights = [](float t) { return V4{((-0.5f * t + 1) * t - 0.5f) * t, (1.5f * t - 2.5f) * t * t + 1, ((-1.5f * t + 2) * t + 0.5f) * t, (0.5f * t - 0.5f) * t * t}; };
        parallel(height, 16, [&](int from, int until) {
            for (int y = from; y < until; y++) {
                const float dy = y + 0.5f - height / 2.f;
                for (int x = 0; x < width; x++) {
                    const float dx = x + 0.5f - width / 2.f, sx = dx * c + dy * s + srcW / 2.f - 0.5f, sy = dy * c - dx * s + srcH / 2.f - 0.5f;
                    const int x0 = (int)std::floor(sx), y0 = (int)std::floor(sy);
                    const V4 a = weights(sx - x0), b = weights(sy - y0);
                    V4 R = {0, 0, 0, 0}, G = R, B = R;
                    const bool inside = x0 >= 1 && x0 + 2 < srcW;
                    for (int j = 0; j < 4; j++) {
                        const int32_t* line = p + (size_t)min(max(y0 - 1 + j, 0), srcH - 1) * srcW;
                        I4 v;
                        if (inside) memcpy(&v, line + x0 - 1, sizeof v);
                        else for (int i = 0; i < 4; i++) v[i] = line[min(max(x0 - 1 + i, 0), srcW - 1)];
                        R += __builtin_convertvector(v >> 20 & 1023, V4) * b[j];
                        G += __builtin_convertvector(v >> 10 & 1023, V4) * b[j];
                        B += __builtin_convertvector(v & 1023, V4) * b[j];
                    }
                    R *= a, G *= a, B *= a;
                    auto level = [](V4 c) { return (int32_t)(clamp(c[0] + c[1] + c[2] + c[3], 0, 1023) + 0.5f); };
                    out.p[(size_t)y * width + x] = level(R) << 20 | level(G) << 10 | level(B);
                }
            }
        });
    } catch (...) {
        raise(env);
    }
}

/** Perspective, scale and bent edges, as turned() with a Warp in Turn.kt. */
extern "C" JNIEXPORT void JNICALL Java_com_xlab_core_NativeImage_warp(
    JNIEnv* env, jclass, jintArray source, jint srcW, jint srcH, jfloatArray matrix, jfloat bend, jint fill, jintArray target, jint width, jint height) {
    typedef float V4 __attribute__((vector_size(16)));
    typedef int32_t I4 __attribute__((vector_size(16)));
    try {
        PoolUser user;
        FloatArg ma(env, matrix);
        IntArg in(env, source), out(env, target, true);
        const int32_t* p = in.p;
        const float* m = ma.p;
        const float half = max(srcW, srcH) / 2.f;
        auto weights = [](float t) { return V4{((-0.5f * t + 1) * t - 0.5f) * t, (1.5f * t - 2.5f) * t * t + 1, ((-1.5f * t + 2) * t + 0.5f) * t, (0.5f * t - 0.5f) * t * t}; };
        parallel(height, 16, [&](int from, int until) {
            for (int y = from; y < until; y++) for (int x = 0; x < width; x++) {
                const float u = (x + 0.5f - width / 2.f) / half, v = (y + 0.5f - height / 2.f) / half;
                const float q = 1 / max(m[6] * u + m[7] * v + m[8], 0.05f), a = (m[0] * u + m[1] * v + m[2]) * q, b = (m[3] * u + m[4] * v + m[5]) * q, d = 1 + bend * (a * a + b * b);
                float sx = a * d * half + srcW / 2.f - 0.5f, sy = b * d * half + srcH / 2.f - 0.5f;
                if (!fill && !(sx >= -0.5f && sy >= -0.5f && sx <= srcW - 0.5f && sy <= srcH - 0.5f)) { out.p[(size_t)y * width + x] = 0; continue; }
                sx = clamp(sx, -1, srcW), sy = clamp(sy, -1, srcH);
                const int x0 = (int)std::floor(sx), y0 = (int)std::floor(sy);
                const V4 wx = weights(sx - x0), wy = weights(sy - y0);
                V4 R = {0, 0, 0, 0}, G = R, B = R;
                const bool inside = x0 >= 1 && x0 + 2 < srcW;
                for (int j = 0; j < 4; j++) {
                    const int32_t* line = p + (size_t)min(max(y0 - 1 + j, 0), srcH - 1) * srcW;
                    I4 c;
                    if (inside) memcpy(&c, line + x0 - 1, sizeof c);
                    else for (int i = 0; i < 4; i++) c[i] = line[min(max(x0 - 1 + i, 0), srcW - 1)];
                    R += __builtin_convertvector(c >> 20 & 1023, V4) * wy[j];
                    G += __builtin_convertvector(c >> 10 & 1023, V4) * wy[j];
                    B += __builtin_convertvector(c & 1023, V4) * wy[j];
                }
                R *= wx, G *= wx, B *= wx;
                auto level = [](V4 c) { return (int32_t)(clamp(c[0] + c[1] + c[2] + c[3], 0, 1023) + 0.5f); };
                out.p[(size_t)y * width + x] = level(R) << 20 | level(G) << 10 | level(B);
            }
        });
    } catch (...) {
        raise(env);
    }
}

#include "detail.h"

/** How many threads the heavy work may use (0 for all) and whether it stays on the economical cores. */
extern "C" JNIEXPORT void JNICALL Java_com_xlab_core_NativeImage_pace(JNIEnv*, jclass, jint threads, jboolean gentle) {
    crew.pace(threads, gentle);
}

/** How long the steps of the last merge or develop took. */
extern "C" JNIEXPORT jstring JNICALL Java_com_xlab_core_NativeImage_timing(JNIEnv* env, jclass) {
    return env->NewStringUTF(watch.read().c_str());
}

static void yuvBand(const uint8_t* Y, jint yStride, const uint8_t* U, const uint8_t* V, jint cStride, jint cStep, jint width, jint height, jint from, jint until, int32_t* target) {
    const int cw = width / 2, ch = height / 2;
    Floats us(cw), vs(cw);
    std::vector<uint8_t> line(width);
    auto pack = [](float v) { return min(max((int)(v * (1023 / 255.f) + 0.5f), 0), 1023); };
    for (int row = from; row < until; row++) {
        memcpy(line.data(), Y + (size_t)row * yStride, width);
        float fy = clamp((row - 0.5f) / 2, 0, ch - 1.f);
        int c0 = (int)fy, c1 = min(c0 + 1, ch - 1);
        float ay = fy - c0;
        for (int i = 0; i < cw; i++) {
            size_t a = (size_t)c0 * cStride + i * cStep, b = (size_t)c1 * cStride + i * cStep;
            us[i] = U[a] * (1 - ay) + U[b] * ay - 128;
            vs[i] = V[a] * (1 - ay) + V[b] * ay - 128;
        }
        int32_t* out = target + (size_t)row * width;
        for (int x = 0; x < width; x++) {
            float fx = clamp((x - 0.5f) / 2, 0, cw - 1.f);
            int x0 = (int)fx, x1 = min(x0 + 1, cw - 1);
            float ax = fx - x0, cb = us[x0] + (us[x1] - us[x0]) * ax, cr = vs[x0] + (vs[x1] - vs[x0]) * ax, l = line[x];
            out[x] = pack(l + 1.402f * cr) << 20 | pack(l - 0.344136f * cb - 0.714136f * cr) << 10 | pack(l + 1.772f * cb);
        }
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_xlab_core_NativeImage_yuvRows(
    JNIEnv* env, jclass, jobject yBuffer, jint yStride, jobject uBuffer, jobject vBuffer, jint cStride, jint cStep, jint width, jint height, jint from, jint until,
    jintArray target) {
    auto* Y = (const uint8_t*)env->GetDirectBufferAddress(yBuffer);
    auto* U = (const uint8_t*)env->GetDirectBufferAddress(uBuffer);
    auto* V = (const uint8_t*)env->GetDirectBufferAddress(vBuffer);
    Pinned o(env, target, true);
    if (!Y || !U || !V || !o.p) return;
    yuvBand(Y, yStride, U, V, cStride, cStep, width, height, from, until, (int32_t*)o.p);
}

/** As yuvRows(), writing the packed picture off the Java heap. */
extern "C" JNIEXPORT void JNICALL Java_com_xlab_core_NativeImage_yuvRowsDirect(
    JNIEnv* env, jclass, jobject yBuffer, jint yStride, jobject uBuffer, jobject vBuffer, jint cStride, jint cStep, jint width, jint height, jint from, jint until,
    jobject target) {
    try {
        auto* Y = (const uint8_t*)env->GetDirectBufferAddress(yBuffer);
        auto* U = (const uint8_t*)env->GetDirectBufferAddress(uBuffer);
        auto* V = (const uint8_t*)env->GetDirectBufferAddress(vBuffer);
        auto* out = (int32_t*)direct(env, target, (jlong)width * height * 4, "The packed picture is too small", true);
        if (!Y || !U || !V) throw std::runtime_error("A YUV plane is missing");
        yuvBand(Y, yStride, U, V, cStride, cStep, width, height, from, until, out);
    } catch (...) {
        raise(env);
    }
}
