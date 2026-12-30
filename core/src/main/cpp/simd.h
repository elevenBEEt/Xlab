// Four floats at a time, NEON on the phone and SSE on a computer.
#pragma once

#include "crew.h"

/** Four floats at a time, same math as the scalar loops. Unaligned loads are fine. */
#ifdef __aarch64__
typedef float32x4_t f4;
static inline f4 splat4(float v) { return vdupq_n_f32(v); }
static inline f4 load4(const float* p) { return vld1q_f32(p); }
static inline void store4(float* p, f4 v) { vst1q_f32(p, v); }
static inline f4 add4(f4 a, f4 b) { return vaddq_f32(a, b); }
static inline f4 sub4(f4 a, f4 b) { return vsubq_f32(a, b); }
static inline f4 mul4(f4 a, f4 b) { return vmulq_f32(a, b); }
static inline f4 min4(f4 a, f4 b) { return vminq_f32(a, b); }
static inline f4 max4(f4 a, f4 b) { return vmaxq_f32(a, b); }
static inline f4 div4(f4 a, f4 b) { return vdivq_f32(a, b); }
static inline f4 abs4(f4 a) { return vabsq_f32(a); }
static inline f4 u16_4(const uint16_t* p) { return vcvtq_f32_u32(vmovl_u16(vld1_u16(p))); }
static inline void bayer4(const uint16_t* p, f4& even, f4& odd) {
    const uint16x4x2_t z = vld2_u16(p);
    even = vcvtq_f32_u32(vmovl_u16(z.val[0]));
    odd = vcvtq_f32_u32(vmovl_u16(z.val[1]));
}
static inline void loadBayer8(const float* p, f4& even, f4& odd) {
    const float32x4x2_t z = vld2q_f32(p);
    even = z.val[0];
    odd = z.val[1];
}
static inline void storeBayer8(float* p, f4 even, f4 odd) {
    float32x4x2_t z;
    z.val[0] = even;
    z.val[1] = odd;
    vst2q_f32(p, z);
}
#elif defined(__SSE2__)
typedef __m128 f4;
static inline f4 splat4(float v) { return _mm_set1_ps(v); }
static inline f4 load4(const float* p) { return _mm_loadu_ps(p); }
static inline void store4(float* p, f4 v) { _mm_storeu_ps(p, v); }
static inline f4 add4(f4 a, f4 b) { return _mm_add_ps(a, b); }
static inline f4 sub4(f4 a, f4 b) { return _mm_sub_ps(a, b); }
static inline f4 mul4(f4 a, f4 b) { return _mm_mul_ps(a, b); }
static inline f4 min4(f4 a, f4 b) { return _mm_min_ps(a, b); }
static inline f4 max4(f4 a, f4 b) { return _mm_max_ps(a, b); }
static inline f4 div4(f4 a, f4 b) { return _mm_div_ps(a, b); }
static inline f4 abs4(f4 a) { return _mm_andnot_ps(_mm_set1_ps(-0.f), a); }
static inline f4 u16_4(const uint16_t* p) {
    __m128i v = _mm_loadl_epi64((const __m128i*)p);
    v = _mm_unpacklo_epi16(v, _mm_setzero_si128());
    return _mm_cvtepi32_ps(v);
}
static inline void bayer4(const uint16_t* p, f4& even, f4& odd) {
    const f4 a = u16_4(p), b = u16_4(p + 4);
    even = _mm_shuffle_ps(a, b, _MM_SHUFFLE(2, 0, 2, 0));
    odd = _mm_shuffle_ps(a, b, _MM_SHUFFLE(3, 1, 3, 1));
}
static inline void loadBayer8(const float* p, f4& even, f4& odd) {
    const f4 a = _mm_loadu_ps(p), b = _mm_loadu_ps(p + 4);
    even = _mm_shuffle_ps(a, b, _MM_SHUFFLE(2, 0, 2, 0));
    odd = _mm_shuffle_ps(a, b, _MM_SHUFFLE(3, 1, 3, 1));
}
static inline void storeBayer8(float* p, f4 even, f4 odd) {
    _mm_storeu_ps(p, _mm_unpacklo_ps(even, odd));
    _mm_storeu_ps(p + 4, _mm_unpackhi_ps(even, odd));
}
#endif
#if defined(__aarch64__) || defined(__SSE2__)
static inline f4 madd4(f4 a, f4 b, f4 c) { return add4(a, mul4(b, c)); }
static inline f4 clamp4(f4 v, float lo, float hi) { return min4(max4(v, splat4(lo)), splat4(hi)); }
#endif
