// The heavy image math. It does the same as the Kotlin in Merge.kt, Align.kt, Develop.kt,
// Light.kt and RenderPhoto.kt, which stays as the readable reference that NativeTest compares this with.
//
// Sections:
//   pool              working memory handed on between strips
//   threads           Crew and parallel jobs
//   timing            Stopwatch for the test record
//   SIMD              four floats at a time, NEON or SSE
//   alignment
//   merge
//   develop
//   noise reduction
//   final picture
//   JPEG
//   glow map          as Light.kt
//   Java side         JNI
#include <jni.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <ctime>
#include <cmath>
#include <condition_variable>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <exception>
#include <functional>
#include <mutex>
#include <new>
#include <stdexcept>
#include <string>
#include <thread>
#include <unordered_map>
#include <type_traits>
#include <vector>

#ifdef __linux__
#include <sched.h>
#include <unistd.h>
#endif
#ifdef __aarch64__
#include <arm_neon.h>
#include <sys/auxv.h>
#elif defined(__SSE2__)
#include <emmintrin.h>
#endif

using std::max;
using std::min;
using Floats = std::vector<float>;

// ---------------------------------------------------------------- pool

/**
 * Working memory that is handed on instead of given back. Asking Android for the same megabytes again for every strip of a
 * photo costs time and heat, because it clears each page first. Everything is given back when the photo is done.
 */
class Pool {
    std::mutex guard;
    std::unordered_map<size_t, std::vector<void*>> idle;
    int users = 0;

public:
    void* take(size_t bytes) {
        {
            std::lock_guard<std::mutex> hold(guard);
            auto& list = idle[bytes];
            if (!list.empty()) {
                void* p = list.back();
                list.pop_back();
                return p;
            }
        }
        return ::operator new(bytes);
    }
    void give(void* p, size_t bytes) noexcept {
        std::lock_guard<std::mutex> hold(guard);
        if (users > 0) try {
            idle[bytes].push_back(p);
            return;
        } catch (...) {
        }
        ::operator delete(p);
    }
    void enter() {
        std::lock_guard<std::mutex> hold(guard);
        users++;
    }
    void leave() {
        std::lock_guard<std::mutex> hold(guard);
        if (--users > 0) return;
        for (auto& list : idle) for (void* p : list.second) ::operator delete(p);
        idle.clear();
    }
};
static Pool pool;
struct PoolUser {
    PoolUser() { pool.enter(); }
    ~PoolUser() { pool.leave(); }
};

/** Memory from the pool. New elements are NOT zero: whoever makes a Work fills all of it. */
template <class T>
struct Reuse {
    typedef T value_type;
    Reuse() = default;
    template <class U> Reuse(const Reuse<U>&) {}
    T* allocate(size_t n) { return (T*)pool.take(n * sizeof(T)); }
    void deallocate(T* p, size_t n) { pool.give(p, n * sizeof(T)); }
    template <class U> void construct(U* p) { ::new ((void*)p) U; }
    template <class U, class... A> void construct(U* p, A&&... a) { ::new ((void*)p) U(std::forward<A>(a)...); }
    template <class U> bool operator==(const Reuse<U>&) const { return true; }
    template <class U> bool operator!=(const Reuse<U>&) const { return false; }
};
using Work = std::vector<float, Reuse<float>>;

// ---------------------------------------------------------------- threads

/**
 * Threads that wait between jobs instead of being made anew for each. A photo has dozens of short jobs. Android judges a new
 * thread as idle and gives it a slow core at a low speed, so threads that never get old never get fast.
 */
class Crew {
    std::mutex one, guard;
    std::condition_variable wake, done;
    std::vector<std::thread> helpers;
    const std::function<void()>* job = nullptr;
    uint64_t round = 0;
    int wanted = 0, running = 0;
    std::atomic<int> size{0};
    std::atomic<bool> gentle{false};
    std::atomic<int> fewest{CPUS};
    std::atomic<int> last{1};
    static constexpr int CPUS = 1 << 20;
    static thread_local bool inside;

    /** What the phone has, not what this thread may use: hardware_concurrency counts only those on some systems. */
    static int present() {
#ifdef __linux__
        // asked once, as the answer is read from files each time
        static const int all = max((int)sysconf(_SC_NPROCESSORS_CONF), max((int)std::thread::hardware_concurrency(), 1));
        return all;
#else
        return max((int)std::thread::hardware_concurrency(), 1);
#endif
    }
    static int cores() { return min(present(), 8); }

    /** How many cores this thread may run on right now, after the phone or [settle] has had its say. */
    static int allowed() {
#ifdef __linux__
        cpu_set_t now;
        if (sched_getaffinity(0, sizeof now, &now) == 0) {
            const int n = CPU_COUNT(&now);
            if (n > 0) return n;
        }
#endif
        return present();
    }

    /**
     * Keeps this thread on the economical cores, or lets it run anywhere. A phone may hold threads to a few cores by itself, and a new
     * thread inherits that from the one that made it, so what this thread may use is looked up each time and never assumed.
     */
    void settle(bool gentle) {
#ifdef __linux__
        static const cpu_set_t frugal = [] {
            long speed[8] = {}, top = 0;
            for (int i = 0; i < cores(); i++) {
                char path[80];
                snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", i);
                if (FILE* f = fopen(path, "r")) {
                    if (fscanf(f, "%ld", &speed[i]) != 1) speed[i] = 0;
                    fclose(f);
                }
                top = max(top, speed[i]);
            }
            cpu_set_t set;
            CPU_ZERO(&set);
            for (int i = 0; i < cores(); i++) if (speed[i] > 0 && speed[i] < top) CPU_SET(i, &set);
            return set;
        }();
        cpu_set_t all, now;
        CPU_ZERO(&all);
        for (int i = 0; i < present(); i++) CPU_SET(i, &all);
        const cpu_set_t& set = gentle && CPU_COUNT(&frugal) > 0 ? frugal : all;
        if (sched_getaffinity(0, sizeof now, &now) == 0) {
            if (CPU_EQUAL(&now, &set)) return;
            int few = fewest;
            // on every core or on those this app chose itself, nobody else holds it
            if (!CPU_EQUAL(&now, &all) && !CPU_EQUAL(&now, &frugal)) while (CPU_COUNT(&now) < few && !fewest.compare_exchange_weak(few, CPU_COUNT(&now))) {}
        }
        sched_setaffinity(0, sizeof set, &set);  // a phone that refuses this is only less gentle
#endif
    }

    void serve(int index) {
        inside = true;
        uint64_t seen = 0;
        for (;;) {
            const std::function<void()>* now;
            {
                std::unique_lock<std::mutex> hold(guard);
                wake.wait(hold, [&] { return round != seen; });
                seen = round;
                if (index >= wanted) continue;
                now = job;
            }
            settle(gentle);
            (*now)();
            std::lock_guard<std::mutex> hold(guard);
            if (--running == 0) done.notify_one();
        }
    }

public:
    /** 0 threads means every core. Gentle work stays on the economical cores. */
    void pace(int threads, bool soft) {
        size = threads;
        gentle = soft;
    }

    /** To how many cores the phone had held a thread since the last call, or nothing if it had held none. */
    std::string held() {
        const int few = fewest.exchange(CPUS);
        return few == CPUS ? "" : "held to " + std::to_string(few) + " of " + std::to_string(present()) + " cores";
    }

    /** Threads this job may use: the pace, the phone's cores, and whatever those cores the process may still run on. */
    int budget() {
        const int asked = size > 0 ? min((int)size, cores()) : cores();
        return max(1, min(asked, min(allowed(), cores())));
    }

    int threads() const { return last; }

    void run(const std::function<void()>& body) {
        if (inside) return body();
        std::lock_guard<std::mutex> turn(one);
        settle(gentle);
        // Count cores after settle. settle may lift a hold this thread was born with. A kernel cpuset the phone set cannot be
        // widened, so allowed() then stays at those few cores. A taskset hold on a computer can be widened, and is not that.
        const int count = budget();
        last = count;
        if (count < 2) {
            inside = true;
            body();
            inside = false;
            settle(false);
            return;
        }
        while ((int)helpers.size() < count - 1) {
            const int index = (int)helpers.size();
            helpers.emplace_back([this, index] { serve(index); });
        }
        {
            std::lock_guard<std::mutex> hold(guard);
            job = &body;
            wanted = running = count - 1;
            round++;
        }
        wake.notify_all();
        inside = true;
        body();
        inside = false;
        std::unique_lock<std::mutex> hold(guard);
        done.wait(hold, [&] { return running == 0; });
        settle(false);
    }
};
thread_local bool Crew::inside = false;
static Crew& crew = *new Crew;  // never taken down, its threads just sleep

template <class F>
static void parallel(int total, int step, F work) {
    std::atomic<int> next{0};
    std::exception_ptr failure;
    std::mutex guard;
    crew.run([&] {
        try {
            for (;;) {
                int from = next.fetch_add(step);
                if (from >= total) break;
                work(from, min(from + step, total));
            }
        } catch (...) {
            std::lock_guard<std::mutex> hold(guard);
            failure = std::current_exception();
            next = total;
        }
    });
    if (failure) std::rethrow_exception(failure);
}

// ---------------------------------------------------------------- timing

/** How long the steps of the last photo took and how many cores were busy meanwhile, for the test record. */
class Stopwatch {
    std::mutex guard;
    std::string text;
    std::chrono::steady_clock::time_point last;
    double worked = 0;

    /** Milliseconds all cores together have worked for this app. */
    static double work() {
        timespec t{};
        clock_gettime(CLOCK_PROCESS_CPUTIME_ID, &t);
        return t.tv_sec * 1e3 + t.tv_nsec / 1e6;
    }

public:
    void start() {
        std::lock_guard<std::mutex> hold(guard);
        text.clear();
        crew.held();
        last = std::chrono::steady_clock::now();
        worked = work();
    }
    void lap(const char* name) {
        std::lock_guard<std::mutex> hold(guard);
        const std::string held = crew.held();
        if (!held.empty()) text += (text.empty() ? "" : ", ") + held;
        const auto now = std::chrono::steady_clock::now();
        const double took = std::chrono::duration<double, std::milli>(now - last).count(), all = work();
        text += (text.empty() ? "" : ", ") + std::string(name) + " " + std::to_string((int)took);
        // too short a step says nothing
        if (took >= 30) {
            char cores[32];
            snprintf(cores, sizeof cores, " by %.1f cores", (all - worked) / took);
            text += cores;
        }
        last = now;
        worked = all;
    }
    /** Something found out on the way, as a share of 1. */
    void note(const char* name, float share) {
        std::lock_guard<std::mutex> hold(guard);
        char number[32];
        snprintf(number, sizeof number, " %.1f %%", share * 100);
        text += (text.empty() ? "" : ", ") + std::string(name) + number;
    }
    std::string read() {
        std::lock_guard<std::mutex> hold(guard);
        if (text.empty()) return text;
        const int n = crew.threads();
        return text + ", " + std::to_string(n) + (n == 1 ? " thread" : " threads");
    }
};
static Stopwatch watch;

static inline float clamp(float v, float lo, float hi) { return min(max(v, lo), hi); }

// ---------------------------------------------------------------- SIMD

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

// ---------------------------------------------------------------- alignment

// Brightness per 2x2 block as whole numbers up to 4095, so sixteen rows of differences fit in 16 bits
struct Gray {
    int w = 0, h = 0;
    std::vector<uint16_t, Reuse<uint16_t>> d;
    Gray() = default;
    Gray(int w, int h) : w(w), h(h), d((size_t)w * h) {}
};

struct Motion {
    int columns, rows;
    std::vector<int> x, y;
    Motion(int c, int r) : columns(c), rows(r), x(c * r), y(c * r) {}
};

/** A picture at full, half, quarter and eighth size. The full one is kept elsewhere. */
struct Pyramid {
    const Gray* full = nullptr;
    std::vector<Gray> less;
    int size() const { return 1 + (int)less.size(); }
    const Gray& operator[](int level) const { return level == 0 ? *full : less[level - 1]; }
};

static void halveRows(const Gray& g, Gray& n, int from, int until) {
    for (int y = from; y < until; y++) {
        const uint16_t* a = &g.d[(size_t)2 * y * g.w];
        const uint16_t* b = a + g.w;
        uint16_t* o = &n.d[(size_t)y * n.w];
        for (int x = 0; x < n.w; x++) o[x] = (uint16_t)((a[2 * x] + a[2 * x + 1] + b[2 * x] + b[2 * x + 1] + 2) >> 2);
    }
}

/** Whether a level this big gets another one below it. */
static bool goesOn(int levels, const Gray& last) { return levels < 4 && min(last.w, last.h) >= 48; }

/** Adds the smaller levels to a pyramid that has its full size and perhaps its half. */
static void complete(Pyramid& p) {
    while (goesOn(p.size(), p[p.size() - 1])) {
        const Gray& g = p[p.size() - 1];
        Gray n(g.w / 2, g.h / 2);
        parallel(n.h, 32, [&](int from, int until) { halveRows(g, n, from, until); });
        p.less.push_back(std::move(n));
    }
}

static const float NONE = 3.4e38f;

/** Sum of absolute differences of [n] neighboring blocks, eight at a time where the processor can. */
static inline uint32_t sadRow(const uint16_t* a, const uint16_t* b, int n) {
    uint32_t sum = 0;
    int x = 0;
#ifdef __aarch64__
    uint32x4_t acc = vdupq_n_u32(0);
    for (; x + 8 <= n; x += 8) acc = vaddq_u32(acc, vpaddlq_u16(vabdq_u16(vld1q_u16(a + x), vld1q_u16(b + x))));
    sum = vaddvq_u32(acc);
#elif defined(__SSE2__)
    __m128i acc = _mm_setzero_si128();
    for (; x + 8 <= n; x += 8) {
        const __m128i va = _mm_loadu_si128((const __m128i*)(a + x)), vb = _mm_loadu_si128((const __m128i*)(b + x));
        const __m128i d = _mm_or_si128(_mm_subs_epu16(va, vb), _mm_subs_epu16(vb, va));
        acc = _mm_add_epi32(acc, _mm_unpacklo_epi16(d, _mm_setzero_si128()));
        acc = _mm_add_epi32(acc, _mm_unpackhi_epi16(d, _mm_setzero_si128()));
    }
    alignas(16) uint32_t parts[4];
    _mm_store_si128((__m128i*)parts, acc);
    sum = parts[0] + parts[1] + parts[2] + parts[3];
#endif
    for (; x < n; x++) sum += (uint32_t)std::abs(a[x] - b[x]);
    return sum;
}

/** Sum of differences over a 16x16 tile, or anything above [stop] once it is past that. */
static inline uint32_t tileDifference(const uint16_t* a, int aw, const uint16_t* b, int bw, uint32_t stop) {
#ifdef __aarch64__
    uint16x8_t l = vdupq_n_u16(0), r = l;
    uint32_t sum = 0;
    for (int y = 0; y < 16; y += 4) {
        for (int k = 0; k < 4; k++, a += aw, b += bw) {
            l = vabaq_u16(l, vld1q_u16(a), vld1q_u16(b));
            r = vabaq_u16(r, vld1q_u16(a + 8), vld1q_u16(b + 8));
        }
        sum = vaddlvq_u16(l) + vaddlvq_u16(r);
        if (sum > stop) break;
    }
    return sum;
#else
    uint32_t sum = 0;
    for (int y = 0; y < 16 && sum <= stop; y++, a += aw, b += bw) sum += sadRow(a, b, 16);
    return sum;
#endif
}

static float difference(const Gray& ref, const Gray& alt, int x0, int y0, int x1, int y1, int dx, int dy, int step, float limit) {
    int left = max(x0, -dx), right = min(x1, alt.w - dx), top = max(y0, -dy), bottom = min(y1, alt.h - dy);
    if (right <= left || bottom <= top || (int64_t)(right - left) * (bottom - top) * 2 < (int64_t)(x1 - x0) * (y1 - y0)) return NONE;
    float count = (float)((right - left + step - 1) / step) * (float)((bottom - top + step - 1) / step);
    float stop = limit >= NONE ? NONE : limit * count;
    if (step == 1 && right - left == 16 && bottom - top == 16) {
        const uint32_t most = (uint32_t)min(stop, 4e9f), sum = tileDifference(&ref.d[(size_t)top * ref.w + left], ref.w, &alt.d[(size_t)(top + dy) * alt.w + left + dx], alt.w, most);
        return sum > most ? NONE : sum / count;
    }
    float sum = 0;
    for (int y = top; y < bottom; y += step) {
        const uint16_t* a = &ref.d[(size_t)y * ref.w];
        const uint16_t* b = &alt.d[(size_t)(y + dy) * alt.w] + dx;
        uint32_t line = 0;
        if (step == 1) line = sadRow(a + left, b + left, right - left);
        else for (int x = left; x < right; x += step) line += (uint32_t)std::abs(a[x] - b[x]);
        sum += line;
        if (sum > stop) return NONE;
    }
    return sum / count;
}

static Motion align(const Pyramid& ref, const Pyramid& alt) {
    const int tile = 16, search = 3, last = ref.size() - 1;
    int gx = 0, gy = 0;
    for (int level = last; level >= 0; level--) {
        const Gray& r = ref[level];
        int reach = level == last ? min(16, min(r.w, r.h) / 4) : 2;
        gx *= 2;
        gy *= 2;
        int step = level == 0 ? 4 : level == 1 ? 2 : 1, mx = r.w / 8, my = r.h / 8, side = 2 * reach + 1;
        Floats cost(side * side);
        parallel(side, 1, [&](int from, int until) {
            for (int j = from; j < until; j++) {
                float best = NONE;
                for (int i = 0; i < side; i++) {
                    float d = difference(r, alt[level], mx, my, r.w - mx, r.h - my, gx + i - reach, gy + j - reach, step, best);
                    cost[j * side + i] = d;
                    best = min(best, d);
                }
            }
        });
        int at = (int)(std::min_element(cost.begin(), cost.end()) - cost.begin());
        gx += at % side - reach;
        gy += at / side - reach;
    }
    int start = min(2, last);
    Motion coarse(1, 1);
    for (int level = start; level >= 0; level--) {
        const Gray& r = ref[level];
        const Gray& a = alt[level];
        Motion field((r.w + tile - 1) / tile, (r.h + tile - 1) / tile);
        int wholeX = gx >> level, wholeY = gy >> level;
        parallel(field.rows, 2, [&](int from, int until) {
            for (int ty = from; ty < until; ty++) for (int tx = 0; tx < field.columns; tx++) {
                int x0 = min(tx * tile, max(0, r.w - tile)), y0 = min(ty * tile, max(0, r.h - tile));
                int x1 = min(x0 + tile, r.w), y1 = min(y0 + tile, r.h);
                int bx = wholeX, by = wholeY;
                float best = difference(r, a, x0, y0, x1, y1, bx, by, 1, NONE);
                auto consider = [&](int dx, int dy) {
                    float d = difference(r, a, x0, y0, x1, y1, dx, dy, 1, best * 0.97f);
                    if (d < best * 0.97f) {
                        best = d;
                        bx = dx;
                        by = dy;
                    }
                };
                if (level != start) {
                    int p = min(ty / 2, coarse.rows - 1) * coarse.columns + min(tx / 2, coarse.columns - 1);
                    consider(coarse.x[p] * 2, coarse.y[p] * 2);
                }
                int cx = bx, cy = by, reach = level == start ? search + 1 : 2;
                for (int dy = cy - reach; dy <= cy + reach; dy++) for (int dx = cx - reach; dx <= cx + reach; dx++)
                    if (dx != cx || dy != cy) consider(dx, dy);
                field.x[ty * field.columns + tx] = bx;
                field.y[ty * field.columns + tx] = by;
            }
        });
        coarse = std::move(field);
    }
    return coarse;
}

// ---------------------------------------------------------------- merge

struct Frame {
    const uint8_t* data;
    int stride;
    float ratio = 1, noiseS = 0, noiseO = 0;  // as FrameLight in Merge.kt
    int index = 0, amount = 0;  // which one it is, and how much of the sensor's pattern it holds
};

static const float SHADE = 0.002f, SLACK = 0.1f, BLOWN = 0.95f, TINT = 0.03f;  // as in Merge.kt
static const int REACH = 3;

struct Merge {
    int width, height;
    float black[4], white, noiseS, noiseO, whiteLight[4], tints = 0;
    float *sum, *weight;
    bool bracketed = false;
    const int8_t* pattern = nullptr;  // as SensorPattern.kt
    int patternStride = 0;

    typedef std::vector<uint16_t, Reuse<uint16_t>> Numbers;

    /** A frame in fast memory, with everything needed to line it up. */
    struct Loaded {
        Frame frame;
        Numbers raw, blur;  // blur holds the sums of 3x3 blocks
        Gray gray, shown;   // shown only when it differs from gray
        Pyramid pyramid;
        Motion motion{1, 1};
        Floats placeX, placeY;  // where each tile of the darkest frame lies, to a fraction of a block
        Floats seen;            // shown() of every block, filled for the reference and the darkest frame
        float ratio = 1, inverse = 1, altS = 0, altO = 0, worth = 1;
        bool darkest = false;
        float shaken = 0;            // 1 when the hand shook differently than in the reference
        Floats alike;                // 0 for tiles that show another color than the reference. Empty when all are 1
        std::vector<uint8_t> moved;  // tiles in or beside which something moved by itself
    };

    /** What the pixels around one say about it, as Around in Merge.kt: their average, and how bright they are at most. */
    template <class At>
    std::pair<float, float> around(int x, int y, At at) const {
        const float own = whiteLight[(y & 1) * 2 + (x & 1)];
        float average = 0, most = 0, lit = 0, next = 0;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) if (i || j) {
            const float far = at(x + 2 * i, y + 2 * j), away = (at(x + 3 * i, y + 3 * j) + at(x - 3 * i, y - 3 * j)) / 2;
            average += far * 0.125f;
            most = max(most, far);
            const float beside = (at(x + i, y + j) - away) * own / whiteLight[((y + j) & 1) * 2 + ((x + i) & 1)];
            if (beside > lit) { next = lit; lit = beside; } else next = max(next, beside);
        }
        if (next < lit * 0.25f) lit = next;  // a lamp shines on more than one of them
        return {average, max(most, average + lit)};
    }

    static int inside(int i, int size) { return i < 0 ? i + 6 : i >= size ? i - 6 : i; }

    /** Goes through the three outermost rows and columns, where some of the pixels around are missing. */
    template <class Use>
    void alongTheEdge(Use use) const {
        for (int y = 0; y < height; y++) {
            const bool whole = y < 3 || y >= height - 3;
            for (int x = 0; x < width; x++) {
                if (!whole && x == 3) x = width - 3;
                use(x, y);
            }
        }
    }

    // As in Merge.kt: one or two pixels far brighter than everything around them are the sensor's fault
    void findStuck(const Numbers& raw, int from, int until, float noiseS, float noiseO, std::vector<uint16_t>& odd, std::vector<std::pair<size_t, uint16_t>>& found) const {
        const float range = white - (black[0] + black[1] + black[2] + black[3]) / 4, floor = 6 * std::sqrt(noiseO) * range;
        for (int y = max(from, 3); y < min(until, height - 3); y++) {
            const uint16_t* a = &raw[(size_t)y * width];
            // a quick test for the whole row first; almost nothing passes it
            uint16_t* __restrict o = odd.data();
            uint16_t any = 0;
            const float b0 = black[(y & 1) * 2], b1 = black[(y & 1) * 2 + 1];
            const int low = (int)min(b0, b1), extra = (int)floor;
            const int16_t start = (int16_t)min(low + extra, 32767), shift = (int16_t)clamp((float)(low - 2 * (int)std::ceil(max(b0, b1)) + extra), -32767, 32767);
            if (white < 8192) {
                // sixteen bits are enough for these numbers
                for (int x = 2; x < width - 2; x++) {
                    int16_t v = (int16_t)a[x], sides = (int16_t)max(a[x - 2], a[x + 2]);
                    o[x] = (uint16_t)(((int16_t)(v - 2 * sides) > shift) & (v > start));
                    any |= o[x];
                }
            } else for (int x = 2; x < width - 2; x++) {
                int v = a[x], sides = max(a[x - 2], a[x + 2]);
                o[x] = (v > 2 * sides + shift) & (v > start);
                any |= o[x];
            }
            if (!any) continue;
            for (int x = 3; x < width - 3; x++) {
                if (!o[x]) continue;
                auto at = [&](int i, int j) { return raw[(size_t)j * width + i] - black[(j & 1) * 2 + (i & 1)]; };
                const float v = at(x, y);
                if (v <= 2 * max(max(at(x - 2, y), at(x + 2, y)), 0.f) + floor) continue;
                const float top = around(x, y, at).second;
                if (v <= 2 * top + 6 * std::sqrt(noiseS * range * top + noiseO * range * range)) continue;
                found.emplace_back((size_t)y * width + x, (uint16_t)((a[x - 2] + a[x + 2] + a[x - 2 * width] + a[x + 2 * width] + 2) / 4));
            }
        }
    }

    /** How many bits to drop so that four pixels together stay below 4096. */
    int spare() const {
        int s = 0;
        while (4 * white / (1 << s) > 4095) s++;
        return s;
    }

    /** Brightness of 2x2 blocks for one row of blocks. */
    void grayRow(const Numbers& raw, int y, uint16_t* __restrict o, int from, int until) const {
        const uint16_t *a = &raw[(size_t)2 * y * width], *b = a + width;
        const int drop = spare();
        int x = from;
#ifdef __aarch64__
        if (white < 8192) for (; x + 8 <= until; x += 8) {
            const uint16x8x2_t pa = vld2q_u16(a + 2 * x), pb = vld2q_u16(b + 2 * x);
            uint16x8_t s = vaddq_u16(vaddq_u16(pa.val[0], pa.val[1]), vaddq_u16(pb.val[0], pb.val[1]));
            vst1q_u16(o + x, vminq_u16(vshlq_u16(s, vdupq_n_s16((int16_t)-drop)), vdupq_n_u16(4095)));
        }
#endif
        if (white < 8192) for (; x < until; x++) o[x] = min<uint16_t>((uint16_t)(a[2 * x] + a[2 * x + 1] + b[2 * x] + b[2 * x + 1]) >> drop, 4095);
        else for (x = from; x < until; x++) o[x] = (uint16_t)min((a[2 * x] + a[2 * x + 1] + b[2 * x] + b[2 * x + 1]) >> drop, 4095);
    }

    /** As takeFrom in SensorPattern.kt. */
    void takePattern(uint16_t* __restrict v, int y, const Frame& f) const {
        const int8_t* __restrict p = pattern + (size_t)y * patternStride;
        const int32_t much = f.amount, from = y * 2584 + f.index * 2531, high = (int)white - 16, n = width;
        for (int32_t x = 0; x < n; x++) {
            const int32_t now = v[x], less = max(0, now - ((p[x] * much + ((x * 1597 + from) & 4095)) >> 12));
            v[x] = (uint16_t)(now < high ? less : now);
        }
    }

    /**
     * Copies a frame out of the camera's memory, which is slow to read, and prepares it for lining up. Each band of rows goes
     * through all steps while it is still in the processor's cache.
     */
    void load(const Frame& f, Loaded& l, float brightest) const {
        const int w = width / 2, h = height / 2, band = 32;
        const float s = bracketed ? f.noiseS : noiseS, o = bracketed ? f.noiseO : noiseO;
        l.frame = f;
        l.raw.resize((size_t)width * height);
        l.blur.resize((size_t)w * h);
        if (l.gray.w != w || l.gray.h != h) l.gray = Gray(w, h);
        std::vector<std::pair<size_t, uint16_t>> found;
        std::mutex guard;
        parallel(height, band, [&](int from, int until) {
            for (int y = from; y < until; y++) {
                memcpy(&l.raw[(size_t)y * width], f.data + (size_t)y * f.stride, (size_t)width * 2);
                if (pattern && f.amount) takePattern(&l.raw[(size_t)y * width], y, f);
            }
            std::vector<uint16_t> odd(width);
            std::vector<std::pair<size_t, uint16_t>> mine;
            // the first and last three rows of a band need the next band's rows, so they wait
            findStuck(l.raw, from + 3, until - 3, s, o, odd, mine);
            for (int y = from / 2; y < until / 2; y++) grayRow(l.raw, y, &l.gray.d[(size_t)y * w], 0, w);
            if (mine.empty()) return;
            std::lock_guard<std::mutex> hold(guard);
            found.insert(found.end(), mine.begin(), mine.end());
        });
        parallel(height / band + 1, 8, [&](int from, int until) {
            std::vector<uint16_t> odd(width);
            std::vector<std::pair<size_t, uint16_t>> mine;
            for (int k = from; k < until; k++) findStuck(l.raw, k * band - 3, k * band + 3, s, o, odd, mine);
            // the last band may be cut short
            if (until == height / band + 1 && height % band) findStuck(l.raw, max(height - 3, height / band * band + 3), height, s, o, odd, mine);
            std::lock_guard<std::mutex> hold(guard);
            found.insert(found.end(), mine.begin(), mine.end());
        });
        // changed only now, so the threads above never read a pixel while it changes
        for (auto& p : found) l.raw[p.first] = p.second;
        for (auto& p : found) {
            const int y = (int)(p.first / width) / 2, x = (int)(p.first % width) / 2;
            grayRow(l.raw, y, &l.gray.d[(size_t)y * w], x, x + 1);
        }

        const float times = bracketed ? brightest / f.ratio : 1;
        const bool same = times == 1;
        if (!same && (l.shown.w != w || l.shown.h != h)) l.shown = Gray(w, h);
        l.pyramid.full = same ? &l.gray : &l.shown;
        l.pyramid.less.clear();
        const bool deeper = goesOn(1, *l.pyramid.full);
        Gray half(deeper ? w / 2 : 0, deeper ? h / 2 : 0);
        const float k = (float)(1 << spare()), mean = (black[0] + black[1] + black[2] + black[3]) / 4;
        parallel(h, band, [&](int from, int until) {
            Numbers t(w);
            for (int y = from; y < until; y++) {
                const uint16_t *a = &l.gray.d[(size_t)max(y - 1, 0) * w], *b = &l.gray.d[(size_t)y * w], *c = &l.gray.d[(size_t)min(y + 1, h - 1) * w];
                for (int x = 0; x < w; x++) t[x] = (uint16_t)(a[x] + b[x] + c[x]);
                uint16_t* out = &l.blur[(size_t)y * w];
                for (int x = 1; x < w - 1; x++) out[x] = (uint16_t)(t[x - 1] + t[x] + t[x + 1]);
                out[0] = (uint16_t)(2 * t[0] + t[1]);
                out[w - 1] = (uint16_t)(2 * t[w - 1] + t[w - 2]);
                if (same) continue;
                // as gray() in Merge.kt: shown as bright as the brightest frame, for comparing positions only
                uint16_t* __restrict show = &l.shown.d[(size_t)y * w];
                const uint16_t *p = &l.raw[(size_t)2 * y * width], *q = p + width;
                const float dark = mean - mean * times, one = 1 / k;
                for (int x = 0; x < w; x++) {
                    const float upper = min(p[2 * x] * times + dark, white) + min(p[2 * x + 1] * times + dark, white);
                    const float lower = min(q[2 * x] * times + dark, white) + min(q[2 * x + 1] * times + dark, white);
                    show[x] = (uint16_t)(int)(max((upper + lower) * one, 0.f) + 0.5f);
                }
            }
            if (deeper) halveRows(*l.pyramid.full, half, from / 2, min(until, h / 2 * 2) / 2);
        });
        if (deeper) l.pyramid.less.push_back(std::move(half));
        complete(l.pyramid);
    }

    /** What lies between four neighbors. */
    static inline float between(const uint16_t* p, int row, float fx, float fy) {
        const float upper = p[0] + ((float)p[1] - p[0]) * fx, lower = p[row] + ((float)p[row + 1] - p[row]) * fx;
        return upper + (lower - upper) * fy;
    }

    /** As measuredRatio() in Merge.kt. */
    float measuredRatio(const Gray& ref, const Gray& alt, const Loaded& l, float claimed) const {
        const float k = (float)(1 << spare()), black4 = (black[0] + black[1] + black[2] + black[3]) / k, one = 1 / (4 * white / k - black4);
        const Motion& m = l.motion;
        double a = 0, r = 0;
        for (int y = 2; y < ref.h - 2; y += 2) for (int x = 2; x < ref.w - 2; x += 4) {
            const int t = min(y / 16, m.rows - 1) * m.columns + min(x / 16, m.columns - 1);
            // a whole block may be off by a pixel, which on a slope looks like another brightness
            const float px = l.darkest ? l.placeX[t] : (float)m.x[t], py = l.darkest ? l.placeY[t] : (float)m.y[t];
            const int wx = (int)std::floor(px), wy = (int)std::floor(py), ax = x + wx, ay = y + wy;
            if (ax < 0 || ay < 0 || ax >= ref.w - 1 || ay >= ref.h - 1) continue;
            float v = (between(&alt.d[(size_t)ay * ref.w + ax], ref.w, px - wx, py - wy) - black4) * one;
            float u = (ref.d[(size_t)y * ref.w + x] - black4) * one;
            if (u < 0.02f || u > 0.48f) continue;
            const uint16_t* here = &ref.d[(size_t)y * ref.w + x];
            if ((std::abs(here[2] - here[-2]) + std::abs(here[2 * ref.w] - here[-2 * ref.w])) * one > 0.15f * u) continue;
            a += v;
            r += u;
        }
        float measured = r > 1 ? (float)(a / r) : claimed;
        return measured / claimed >= 0.8f && measured / claimed <= 1.25f ? measured : claimed;
    }

    /** Measures where the darkest frame lies to a fraction of a block, as in Merge.kt. */
    void placeExactly(const Gray& ref, const Gray& alt, Loaded& l, const std::vector<uint8_t>& lost) const {
        Motion& m = l.motion;
        const int w = ref.w, h = ref.h, n = m.columns * m.rows;
        auto left = [&](int t) { return min(t % m.columns * TILE, max(0, w - TILE)); };
        auto top = [&](int t) { return min(t / m.columns * TILE, max(0, h - TILE)); };
        auto around = [&](int t, int reach, auto use) {
            const int cx = t % m.columns, cy = t / m.columns;
            for (int ty = max(cy - reach, 0); ty <= min(cy + reach, m.rows - 1); ty++) for (int tx = max(cx - reach, 0); tx <= min(cx + reach, m.columns - 1); tx++)
                if (!lost[ty * m.columns + tx]) use(ty * m.columns + tx, tx - cx, ty - cy);
        };
        // a tile that sees one straight edge may slide along it unnoticed. If the way its neighbors went fits it about as well, it goes there
        const std::vector<int> foundX = m.x, foundY = m.y;
        parallel(n, m.columns, [&](int from, int until) {
            for (int t = from; t < until; t++) if (!lost[t]) {
                int xs[25], ys[25], count = 0;
                around(t, 2, [&](int i, int, int) {
                    xs[count] = foundX[i];
                    ys[count++] = foundY[i];
                });
                std::nth_element(xs, xs + count / 2, xs + count);
                std::nth_element(ys, ys + count / 2, ys + count);
                const int mx = xs[count / 2], my = ys[count / 2];
                if (std::abs(mx - foundX[t]) <= 1 && std::abs(my - foundY[t]) <= 1) continue;
                auto misfit = [&](int dx, int dy) { return difference(ref, alt, left(t), top(t), min(left(t) + TILE, w), min(top(t) + TILE, h), dx, dy, 1, NONE); };
                float least = NONE;
                int bx = mx, by = my;
                for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                    const float d = misfit(mx + dx, my + dy);
                    if (d < least) least = d, bx = mx + dx, by = my + dy;
                }
                const float alone = misfit(foundX[t], foundY[t]);
                if (alone < NONE && least > 1.5f * alone + 0.002f / unit) continue;
                m.x[t] = bx;
                m.y[t] = by;
            }
        });
        Floats& px = l.placeX;
        Floats& py = l.placeY;
        px.assign(m.x.begin(), m.x.end());
        py.assign(m.y.begin(), m.y.end());
        const float stay = 0.002f / (unit * unit);
        Floats sums((size_t)5 * n);
        for (int pass = 0; pass < 2; pass++) {
            parallel(n, m.columns, [&](int from, int until) {
                for (int t = from; t < until; t++) {
                    float a = 0, b = 0, c = 0, p = 0, q = 0;
                    const int fx = (int)std::floor(px[t]), fy = (int)std::floor(py[t]), x0 = max(max(left(t), 1), 1 - fx), x1 = min(min(left(t) + TILE, w - 1), w - 2 - fx);
                    const float ax = px[t] - fx, ay = py[t] - fy, k0 = (1 - ax) * (1 - ay), k1 = ax * (1 - ay), k2 = (1 - ax) * ay, k3 = ax * ay;
                    if (!lost[t]) for (int y = max(max(top(t), 1), 1 - fy); y < min(min(top(t) + TILE, h - 1), h - 2 - fy); y += 2 - pass) {  // every second row is enough to start with
                        const uint16_t *r = &ref.d[(size_t)y * w], *u = r - w, *d = r + w, *v = &alt.d[(size_t)(y + fy) * w] + fx, *z = v + w;
                        for (int x = x0; x < x1; x++) {
                            const float gx = (float)((int)r[x + 1] - r[x - 1]) * 0.5f, gy = (float)((int)d[x] - u[x]) * 0.5f;
                            const float e = (float)v[x] * k0 + (float)v[x + 1] * k1 + (float)z[x] * k2 + (float)z[x + 1] * k3 - (float)r[x];
                            a += gx * gx;
                            b += gx * gy;
                            c += gy * gy;
                            p += gx * e;
                            q += gy * e;
                        }
                    }
                    float* o = &sums[(size_t)5 * t];
                    o[0] = a, o[1] = b, o[2] = c, o[3] = p, o[4] = q;
                }
            });
            const Floats x = px, y = py;
            for (int t = 0; t < n; t++) if (!lost[t]) {
                // without anything to go by it stays where it is
                float a = stay, b = 0, c = stay, p = stay * x[t], q = stay * y[t];
                around(t, 1, [&](int i, int dx, int dy) {
                    if (std::fabs(x[i] - x[t]) > 1.5f || std::fabs(y[i] - y[t]) > 1.5f) return;
                    const float k = (dx == 0 ? 1.f : 0.5f) * (dy == 0 ? 1.f : 0.5f), *o = &sums[(size_t)5 * i];
                    a += k * o[0];
                    b += k * o[1];
                    c += k * o[2];
                    p += k * (o[0] * x[i] + o[1] * y[i] - o[3]);
                    q += k * (o[1] * x[i] + o[2] * y[i] - o[4]);
                });
                const float det = a * c - b * b;
                px[t] = clamp((c * p - b * q) / det, m.x[t] - 1.5f, m.x[t] + 1.5f);
                py[t] = clamp((a * q - b * p) / det, m.y[t] - 1.5f, m.y[t] + 1.5f);
            }
        }
    }

    /**
     * Finds out exactly where the darkest frame lies. Tiles with next to nothing but blown out pixels in the reference
     * follow what is around them, as in Merge.kt.
     */
    void place(const Loaded& ref, Loaded& l) const {
        Motion& m = l.motion;
        const int w = width / 2, h = height / 2, n = m.columns * m.rows;
        std::vector<uint8_t> lost(n), known(n);
        const float limit = BLOWN / scale[0] + black[0];
        parallel(m.rows, 4, [&](int from, int until) {
            for (int t = from * m.columns; t < until * m.columns; t++) {
                const int x0 = min(t % m.columns * TILE, max(0, w - TILE)), y0 = min(t / m.columns * TILE, max(0, h - TILE));
                int blown = 0, all = 0;
                for (int y = y0; y < min(y0 + TILE, h); y += 2) {
                    const uint16_t *a = &ref.raw[(size_t)2 * y * width], *b = a + width;
                    for (int x = x0; x < min(x0 + TILE, w); x += 2) {
                        all++;
                        blown += max(max(a[2 * x], a[2 * x + 1]), max(b[2 * x], b[2 * x + 1])) >= limit;
                    }
                }
                lost[t] = 16 * blown > 15 * all;
            }
        });
        placeExactly(ref.pyramid[0], l.pyramid[0], l, lost);
        std::vector<int> all;
        Floats &x = l.placeX, &y = l.placeY;
        for (int i = 0; i < n; i++) {
            known[i] = !lost[i];
            if (lost[i]) all.push_back(i);
        }
        if (all.empty() || (int)all.size() == n) return;
        auto average = [&](int i) {
            int count = 0;
            float sx = 0, sy = 0;
            const int tx = i % m.columns, ty = i / m.columns;
            auto ask = [&](bool there, int j) {
                if (!there || !known[j]) return;
                count++;
                sx += x[j];
                sy += y[j];
            };
            ask(tx > 0, i - 1);
            ask(tx < m.columns - 1, i + 1);
            ask(ty > 0, i - m.columns);
            ask(ty < m.rows - 1, i + m.columns);
            if (!count) return false;
            x[i] = sx / count;
            y[i] = sy / count;
            return true;
        };
        for (std::vector<int> left = all, done, rest; !left.empty(); left.swap(rest)) {
            done.clear();
            rest.clear();
            for (int i : left) (average(i) ? done : rest).push_back(i);
            if (done.empty()) break;
            for (int i : done) known[i] = 1;
        }
        for (int k = 0; k < 20; k++) for (int i : all) average(i);
        for (int i : all) {
            m.x[i] = (int)std::floor(x[i] + 0.5f);
            m.y[i] = (int)std::floor(y[i] + 0.5f);
        }
    }

    int64_t sharpness(const Frame& f) const {
        std::atomic<int64_t> total{0};
        parallel(height / 2, 64, [&](int from, int until) {
            std::vector<uint16_t> rows((size_t)2 * width);
            std::vector<int> block(width / 2);
            int64_t sum = 0;
            for (int y = from + 4; y < until; y += 8) {
                for (int k = 0; k < 2; k++) memcpy(&rows[(size_t)k * width], f.data + (size_t)(2 * y + k) * f.stride, (size_t)width * 2);
                const uint16_t *a = rows.data(), *b = a + width;
                int line = 0;
                for (int x = 0; x < width / 2; x++) block[x] = a[2 * x] + a[2 * x + 1] + b[2 * x] + b[2 * x + 1];
                for (int x = 1; x < width / 2; x++) line += std::abs(block[x] - block[x - 1]);
                sum += line;
            }
            total += sum;
        });
        return total;
    }

    static constexpr int TILE = 16, BAND = 16, TOGETHER = 4;
    float refInverse = 1, refS = 0, refO = 0, anchor = 1, fade[TILE], scale[4], blurScale = 0, blurZero = 0, mean4 = 0, unit = 0;
    Work noise, clear;

    float worthOf(const Frame& f) const { return bracketed ? 1e-6f / (f.noiseS * SHADE / f.ratio + f.noiseO / (f.ratio * f.ratio)) : 1; }

    /** Average brightness of 3x3 blocks of the reference in the light of the darkest frame, for one row. */
    void hereRow(const Loaded& ref, int y, float* __restrict o) const {
        const int w = width / 2;
        const uint16_t* b = &ref.blur[(size_t)y * w];
        const float k = blurScale * refInverse, zero = blurZero * refInverse;
        int x = 0;
#if defined(__aarch64__) || defined(__SSE2__)
        const f4 vk = splat4(k), vz = splat4(zero);
        for (; x + 4 <= w; x += 4) store4(o + x, sub4(mul4(u16_4(b + x), vk), vz));
#endif
        for (; x < w; x++) o[x] = (float)b[x] * k - zero;
    }

    /** Where the reference is open: lowest value within two blocks, then the average within two, for a band of rows. */
    void clearBand(const Loaded& ref, int from, int until) {
        const int w = width / 2, h = height / 2, top = max(0, from - 4), n = min(h, until + 4) - top;
        const float zero = black[0], one = scale[0];
        Work a((size_t)w * n), t((size_t)w * n), edge(w + 4);
        bool blown = false;
        for (int y = 0; y < n; y++) {
            const uint16_t *p = &ref.raw[(size_t)2 * (y + top) * width], *q = p + width;
            float* c = &a[(size_t)y * w];
            const uint16_t limit = (uint16_t)min((int)(0.85f / one + zero), 65535);  // up to here a pixel is fully open
            uint16_t seen = 0;
            for (int x = 0; x < 2 * w; x++) seen = max(seen, max(p[x], q[x]));
            if (seen <= limit) {
                std::fill(c, c + w, 1.f);
                continue;
            }
            blown = true;
            for (int x = 0; x < w; x++) {
                int most = max(max(p[2 * x], p[2 * x + 1]), max(q[2 * x], q[2 * x + 1]));
                c[x] = min(max((0.95f - (most - zero) * one) * 10, 0.f), 1.f);
            }
        }
        if (!blown) return std::fill(&clear[(size_t)from * w], &clear[(size_t)from * w] + (size_t)(until - from) * w, 1.f);
        auto pass = [&](const Work& in, Work& out, bool across, bool lowest) {
            for (int y = 0; y < n; y++) {
                const float* p[5];
                float* o = &out[(size_t)y * w];
                if (across) {
                    memcpy(&edge[2], &in[(size_t)y * w], w * sizeof(float));
                    edge[0] = edge[1] = edge[2];
                    edge[w + 2] = edge[w + 3] = edge[w + 1];
                    for (int k = 0; k < 5; k++) p[k] = &edge[k];
                } else for (int k = 0; k < 5; k++) p[k] = &in[(size_t)min(max(y + k - 2, 0), n - 1) * w];
                if (lowest) for (int x = 0; x < w; x++) o[x] = min(min(min(p[0][x], p[1][x]), min(p[2][x], p[3][x])), p[4][x]);
                else for (int x = 0; x < w; x++) o[x] = (p[0][x] + p[1][x] + p[2][x] + p[3][x] + p[4][x]) * 0.2f;
            }
        };
        pass(a, t, true, true);
        pass(t, a, false, true);
        pass(a, t, true, false);
        pass(t, a, false, false);
        memcpy(&clear[(size_t)from * w], &a[(size_t)(from - top) * w], (size_t)(until - from) * w * sizeof(float));
    }

    /** How well the colors of a frame moved by [mx], [my] fit in one square, 0 to 1. Only what is as bright as the reference counts. */
    float sameColor(const Loaded& ref, const Loaded& l, int left, int top, int mx, int my) const {
        const int w = width / 2, h = height / 2;
        const float light = refS + l.altS, still = refO + l.altO, half = light / 2, rest = still / 2;
        const uint16_t limit = (uint16_t)min((int)(0.85f / scale[0] + black[0]), 65535);
        const float k = blurScale * refInverse, zero = blurZero * refInverse, altK = blurScale * l.inverse, shift = blurZero * l.inverse - zero;
        const int x0 = max(max(left, 0), -mx), n = min(min(left + TILE, w), w - mx) - x0;
        if (n <= 0) return 1;
        uint32_t r[4] = {0, 0, 0, 0}, o[4] = {0, 0, 0, 0}, count = 0;
        for (int y = top < 0 ? top + 12 : top + 4; y < min(top + TILE, h); y += 8) {  // the same rows as in Merge.kt
            if (y + my < 0 || y + my >= h) continue;
            const uint16_t *rb = &ref.blur[(size_t)y * w] + x0, *ab = &l.blur[(size_t)(y + my) * w] + mx + x0;
            const uint16_t *a = &ref.raw[(size_t)2 * y * width] + 2 * x0, *b = a + width, *c = &l.raw[(size_t)2 * (y + my) * width] + 2 * (mx + x0), *d = c + width;
            int32_t near[TILE];
            uint16_t in[TILE];
            for (int x = 0; x < n; x++) {
                const float here = rb[x] * k - zero, off = ab[x] * altK - shift - rb[x] * k;
                near[x] = -(int32_t)(off * off <= half * max(here, 0.f) + rest);
            }
            for (int x = 0; x < n; x++) {
                const uint16_t most = max(max(max(a[2 * x], a[2 * x + 1]), max(b[2 * x], b[2 * x + 1])), max(max(c[2 * x], c[2 * x + 1]), max(d[2 * x], d[2 * x + 1])));
                in[x] = (uint16_t)near[x] & (uint16_t)-(most <= limit);
            }
            for (int x = 0; x < n; x++) count += in[x] & 1;
            auto add = [&](const uint16_t* p, uint32_t& even, uint32_t& odd) {
                uint32_t e = 0, u = 0;
                for (int x = 0; x < n; x++) e += (uint16_t)(p[2 * x] & in[x]), u += (uint16_t)(p[2 * x + 1] & in[x]);
                even += e, odd += u;
            };
            add(a, r[0], r[1]);
            add(b, r[2], r[3]);
            add(c, o[0], o[1]);
            add(d, o[2], o[3]);
        }
        if (count < 4) return 1;
        float refSum[4], altSum[4], refAll = 0, altAll = 0, worst = 1;
        for (int p = 0; p < 4; p++) {
            refAll += refSum[p] = (r[p] - count * black[p]) * scale[p] * refInverse;
            altAll += altSum[p] = (o[p] - count * black[p]) * scale[p] * l.inverse;
        }
        if (altAll <= 0 || refAll <= 0) return 1;
        for (int p = 0; p < 4; p++) {
            const float apart = altSum[p] * refAll / altAll - refSum[p], tint = TINT * refSum[p];
            worst = max(worst, apart * apart / (tint * tint + 6 * (light * max(refSum[p], 0.f) + count * still)));
        }
        return 2 - min(worst, 2.f);
    }

    /** Which tiles show the same color as the reference, as in Merge.kt. */
    void compareColors(const Loaded& ref, Loaded& l) const {
        const Motion& m = l.motion;
        // each square belongs to the four tiles around it, which mostly went the same way
        const int across = m.columns + 1;
        Floats fits((size_t)4 * across * (m.rows + 1), 1);
        std::atomic<bool> any{false};
        parallel(m.rows + 1, 4, [&](int from, int until) {
            for (int y = from; y < until; y++) for (int x = 0; x < across; x++) {
                float* fit = &fits[(size_t)4 * (y * across + x)];
                int mx[4], my[4];
                for (int i = 0; i < 4; i++) {
                    const int tx = x - 1 + i % 2, ty = y - 1 + i / 2;
                    mx[i] = 1 << 20;
                    my[i] = 0;
                    if (tx < 0 || ty < 0 || tx >= m.columns || ty >= m.rows) continue;
                    mx[i] = m.x[ty * m.columns + tx];
                    my[i] = m.y[ty * m.columns + tx];
                    int same = 0;
                    while (mx[same] != mx[i] || my[same] != my[i]) same++;
                    fit[i] = same < i ? fit[same] : sameColor(ref, l, x * TILE - TILE / 2, y * TILE - TILE / 2, mx[i], my[i]);
                    if (fit[i] < 1) any = true;
                }
            }
        });
        l.alike.clear();
        if (!any) return;
        l.alike.assign(m.x.size(), 1);
        for (int y = 0; y <= m.rows; y++) for (int x = 0; x < across; x++) for (int i = 0; i < 4; i++) {
            const int tx = x - 1 + i % 2, ty = y - 1 + i / 2;
            if (tx < 0 || ty < 0 || tx >= m.columns || ty >= m.rows) continue;
            float& own = l.alike[ty * m.columns + tx];
            own = min(own, fits[(size_t)4 * (y * across + x) + i]);
        }
    }

    /** The reference alone, for one row of blocks. */
    void startRow(const Loaded& ref, int y, const float* here) {
        const int w = width / 2;
        const float worth = ref.worth, z0 = black[0], z1 = black[1], z2 = black[2], z3 = black[3];
        float *k = weight + (size_t)y * w, *__restrict top = sum + (size_t)2 * y * width, *__restrict low = top + width;
        const uint16_t *a = &ref.raw[(size_t)2 * y * width], *b = a + width;
        if (bracketed) {
            float* n = &noise[(size_t)y * w];
            int i = 0;
#if defined(__aarch64__) || defined(__SSE2__)
            const f4 ww = splat4(worth * worth), vs = splat4(refS), vo = splat4(refO), z = splat4(0);
            for (; i + 4 <= w; i += 4) store4(n + i, mul4(ww, add4(mul4(vs, max4(load4(here + i), z)), vo)));
#endif
            for (; i < w; i++) n[i] = worth * worth * (refS * max(here[i], 0.f) + refO);
        }
        std::fill(k, k + w, worth);
        const float t = worth * refInverse;
        int x = 0;
#if defined(__aarch64__) || defined(__SSE2__)
        const f4 vt = splat4(t);
        for (; x + 4 <= w; x += 4) {
            f4 a0, a1, b0, b1;
            bayer4(a + 2 * x, a0, a1);
            bayer4(b + 2 * x, b0, b1);
            storeBayer8(top + 2 * x, mul4(mul4(sub4(a0, splat4(z0)), splat4(scale[0])), vt), mul4(mul4(sub4(a1, splat4(z1)), splat4(scale[1])), vt));
            storeBayer8(low + 2 * x, mul4(mul4(sub4(b0, splat4(z2)), splat4(scale[2])), vt), mul4(mul4(sub4(b1, splat4(z3)), splat4(scale[3])), vt));
        }
#endif
        for (; x < w; x++) {
            top[2 * x] = (a[2 * x] - z0) * scale[0] * t;
            top[2 * x + 1] = (a[2 * x + 1] - z1) * scale[1] * t;
            low[2 * x] = (b[2 * x] - z2) * scale[2] * t;
            low[2 * x + 1] = (b[2 * x + 1] - z3) * scale[3] * t;
        }
    }

    /** One more frame for one row of blocks. [allowed] and [alone] say how much it may differ. */
    void addRow(const Loaded& ref, const Loaded& l, int y, const float* here, const float* allowed, const float* alone) {
        const int w = width / 2, h = height / 2, tile = TILE;
        const Motion& motion = l.motion;
        const Numbers& raw = l.raw;
        float *top = sum + (size_t)2 * y * width, *low = top + width, *wy = weight + (size_t)y * w;
        const int yy = y + tile / 2, ty = yy / tile - 1;
        const float fy = fade[yy % tile];
        const int ty0 = min(max(ty, 0), motion.rows - 1), ty1 = min(ty + 1, motion.rows - 1);
        // between two tile centers the same four tiles apply
        for (int start = -tile / 2; start < w; start += tile) {
            const int tx = (start + tile / 2) / tile - 1, x0 = max(start, 0), tx0 = min(max(tx, 0), motion.columns - 1), tx1 = min(tx + 1, motion.columns - 1);
            const int at[4] = {ty0 * motion.columns + tx0, ty0 * motion.columns + tx1, ty1 * motion.columns + tx0, ty1 * motion.columns + tx1};
            auto alike = [&](int k) { return motion.x[k] == motion.x[at[0]] && motion.y[k] == motion.y[at[0]]; };
            const bool same = alike(at[1]) && alike(at[2]) && alike(at[3]);
            int x1 = min(start + tile, w);
            const float* own = l.alike.empty() ? nullptr : l.alike.data();
            const bool tinted = own && min(min(own[at[0]], own[at[1]]), min(own[at[2]], own[at[3]])) < 1;
            // hands usually move the whole picture alike, so go on for as long as the tiles agree
            if (same && !tinted) while (x1 < w) {
                const int next = min((x1 + tile / 2) / tile, motion.columns - 1);
                if (!alike(ty0 * motion.columns + next) || !alike(ty1 * motion.columns + next)) break;
                if (own && min(own[ty0 * motion.columns + next], own[ty1 * motion.columns + next]) < 1) break;
                start += tile;
                x1 = min(x1 + tile, w);
            }
            for (int k = 0; k < (same ? 1 : 4); k++) {
                const int mx = motion.x[at[k]], ay = y + motion.y[at[k]];
                if (ay < 0 || ay >= h) continue;
                float mixed[tile];
                const float across = k < 2 ? 1 - fy : fy;
                if (!same) for (int i = 0; i < tile; i++) mixed[i] = (k & 1 ? fade[i] : 1 - fade[i]) * across * (tinted ? own[at[k]] : 1);
                else if (tinted) for (int i = 0; i < tile; i++) mixed[i] = (own[at[0]] * (1 - fy) + own[at[2]] * fy) * (1 - fade[i]) + (own[at[1]] * (1 - fy) + own[at[3]] * fy) * fade[i];
                const int xa = max(x0, -mx), xb = min(x1, w - mx);
                if (xb <= xa) continue;
                // the average of 3x3 blocks shows what moved, one block alone shows fine texture that does not line up
                const uint16_t *ab = &l.blur[(size_t)ay * w] + mx, *ag = &l.gray.d[(size_t)ay * w] + mx, *rg = &ref.gray.d[(size_t)y * w];
                const uint16_t *a = &raw[(size_t)2 * ay * width] + 2 * mx, *b = a + width;
                if (same && !tinted) add<true>(l, xa, xb, 0, mixed, a, b, ab, ag, rg, here, allowed, alone, top, low, wy, y);
                else add<false>(l, xa, xb, start, mixed, a, b, ab, ag, rg, here, allowed, alone, top, low, wy, y);
            }
        }
    }

    /** Fades out before a pixel is blown out, as open() in Merge.kt. */
    static inline float open(float value) { return min(max((0.95f - value) * 10, 0.f), 1.f); }

    static float tolerance(float seen) { return 0.15f * seen + 0.01f; }

    /** The average of the block at [p], every color cut off where the reference is full. [times] is the light of the reference over this frame's. */
    float shown(const uint16_t* p, float times) const {
        return (min((p[0] - black[0]) * scale[0] * times, 1.f) + min((p[1] - black[1]) * scale[1] * times, 1.f) + min((p[width] - black[2]) * scale[2] * times, 1.f) +
                min((p[width + 1] - black[3]) * scale[3] * times, 1.f)) / 4;
    }

    /** How far [value] lies outside everything a frame shows up to [reach] blocks around a place, from shown() already worked out. */
    float beyondSeen(const Floats& seen, float value, float px, float py, int reach) const {
        const int w = width / 2, h = height / 2, mx = (int)(px + 0.5f), my = (int)(py + 0.5f);
        float low = 1e9f, high = 0;
        for (int y = max(my - reach, 0); y <= min(my + reach, h - 1); y++) for (int x = max(mx - reach, 0); x <= min(mx + reach, w - 1); x++) {
            const float v = seen[(size_t)y * w + x];
            low = min(low, v);
            high = max(high, v);
        }
        return max(max(low - value, value - high), 0.f);
    }

    /** shown() of every block, as in Merge.kt. [times] is 1 for the reference. */
    void fillSeen(const Numbers& raw, float times, Floats& out) const {
        const int w = width / 2, h = height / 2;
        out.resize((size_t)w * h);
        parallel(h, BAND, [&](int from, int until) {
            for (int y = from; y < until; y++) {
                const uint16_t* p = &raw[(size_t)2 * y * width];
                float* o = &out[(size_t)y * w];
                for (int x = 0; x < w; x++) o[x] = shown(p + 2 * x, times);
            }
        });
    }

    /** Finds out whether the hand shook differently in the reference and the darkest frame, and where something moved by itself. As in Merge.kt. */
    void compare(const Loaded& ref, Loaded& l) const {
        const int w = width / 2, h = height / 2, tile = TILE, columns = l.motion.columns, rows = l.motion.rows, n = columns * rows;
        const float *X = l.placeX.data(), *Y = l.placeY.data();
        // smearing an edge makes it less steep. Summed up per tile, upright edges first, then level ones
        std::vector<int> edges((size_t)2 * n), still(n);
        const int limit = (int)std::ceil(BLOWN / scale[0] + black[0]);
        Floats here((size_t)2 * n), there((size_t)2 * n);
        std::vector<uint8_t> found(n);
        // every row of tiles by itself, so no two threads count for the same tile. The last one may be longer
        parallel(rows, 1, [&](int from, int until) {
            for (int y = from * tile + 1; y < (until == rows ? h - 1 : until * tile); y += 2) {
                const float* c = &clear[(size_t)y * w];
                const int yy = y + tile / 2, ty = yy / tile - 1, ty0 = min(max(ty, 0), rows - 1), ty1 = min(ty + 1, rows - 1);
                const float fy = fade[yy % tile];
                for (int x = 1; x < w - 1; x += 2) {
                    if (c[x] >= 1) continue;
                    const int xx = x + tile / 2, tx = xx / tile - 1, tx0 = min(max(tx, 0), columns - 1), tx1 = min(tx + 1, columns - 1);
                    const float fx = fade[xx % tile];
                    const int k[4] = {ty0 * columns + tx0, ty0 * columns + tx1, ty1 * columns + tx0, ty1 * columns + tx1}, near = k[(fx > 0.5f ? 1 : 0) + (fy > 0.5f ? 2 : 0)];
                    auto range = [&](const float* p) { return max(max(p[k[0]], p[k[1]]), max(p[k[2]], p[k[3]])) - min(min(p[k[0]], p[k[1]]), min(p[k[2]], p[k[3]])); };
                    auto between = [&](const float* p) {
                        const float upper = p[k[0]] + (p[k[1]] - p[k[0]]) * fx, lower = p[k[2]] + (p[k[3]] - p[k[2]]) * fx;
                        return upper + (lower - upper) * fy;
                    };
                    const bool together = range(X) <= 1 && range(Y) <= 1;
                    const float px = clamp(x + (together ? between(X) : X[near]), 0, w - 1.f), py = clamp(y + (together ? between(Y) : Y[near]), 0, h - 1.f);
                    const int oy = min(max((int)(py + 0.5f), 1), h - 2), ox = min(max((int)(px + 0.5f), 1), w - 2);
                    const uint16_t* o = &l.raw[(size_t)2 * oy * width + 2 * ox];
                    const float seen = ref.seen[(size_t)y * w + x], own = l.seen[(size_t)oy * w + ox];
                    const int t = min(y / tile, rows - 1) * columns + min(x / tile, columns - 1);
                    still[t] += max(max(o[0], o[1]), max(o[width], o[width + 1])) >= limit;
                    if (std::fabs(own - seen) > tolerance(seen) && beyondSeen(l.seen, seen, px, py, REACH) > 0.3f * seen + 0.02f) found[t] = 1;
                    // between tiles that went different ways something moved, which says nothing about the hand
                    if (together) for (int way = 0; way < 2; way++) {
                        const int step = way ? w : 1;
                        const float p = ref.seen[(size_t)y * w + x + step] - ref.seen[(size_t)y * w + x - step];
                        const float q = l.seen[(size_t)oy * w + ox + step] - l.seen[(size_t)oy * w + ox - step];
                        if (max(std::fabs(p), std::fabs(q)) <= tolerance(seen)) continue;
                        edges[t + way * n]++;
                        here[t + way * n] += p * p;
                        there[t + way * n] += q * q;
                    }
                }
            }
        });
        l.moved.assign(n, 0);
        for (int t = 0; t < n; t++) if (found[t]) for (int y = max(t / columns - 1, 0); y <= min(t / columns + 1, rows - 1); y++) for (int x = max(t % columns - 1, 0); x <= min(t % columns + 1, columns - 1); x++)
            l.moved[y * columns + x] = 1;
        // a shake is everywhere and makes one frame the softer one, so the middle one of all tiles tells
        float middle = 0;
        for (int way = 0; way < 2; way++) {
            Floats steeper;
            for (int t = 0; t < n; t++) if (!l.moved[t] && edges[t + way * n] >= 4) steeper.push_back(std::log2((there[t + way * n] + 1e-3f) / (here[t + way * n] + 1e-3f)));
            if (steeper.empty()) continue;
            std::nth_element(steeper.begin(), steeper.begin() + steeper.size() / 2, steeper.end());
            middle = max(middle, std::fabs(steeper[steeper.size() / 2]));
        }
        l.shaken = clamp((middle - 0.22f) / 0.12f, 0, 1);
        int full = 0;
        for (int t : still) full += t;
        watch.note("edges differ", middle);
        watch.note("full in every frame", 4.f * full / (w * h));  // every second block of every second row was looked at
    }

    /** Mends the blown out pixels of the reference in one row of blocks from exactly where the darkest frame shows them, as in Merge.kt. */
    void mendRow(const Loaded& ref, const Loaded& l, int y, const float* here) {
        const int w = width / 2, h = height / 2, tile = TILE;
        const Motion& m = l.motion;
        const float *c = &clear[(size_t)y * w], times = l.ratio * refInverse;  // of this frame over the reference
        const uint16_t *ra = &ref.raw[(size_t)2 * y * width], *raw = l.raw.data();
        float *out = sum + (size_t)2 * y * width, *n = &noise[(size_t)y * w];
        const int at[4] = {0, 1, width, width + 1}, limit = (int)std::ceil(BLOWN / scale[0] + black[0]);
        auto linear = [&](const uint16_t* p, int k) { return (p[at[k]] - black[k]) * scale[k]; };
        auto most = [&](const uint16_t* p) { return max(max(p[0], p[1]), max(p[width], p[width + 1])); };
        const int yy = y + tile / 2, ty = yy / tile - 1, ty0 = max(ty, 0), ty1 = min(ty + 1, m.rows - 1), row = min(y / tile, m.rows - 1) * m.columns;
        const float fy = fade[yy % tile];
        // what holds between two tile centers: the four tiles there, already mixed from top to bottom
        int nearest[2] = {0, 0}, until = 0;
        float leftX = 0, leftY = 0, rightX = 0, rightY = 0;
        bool together = false;
        for (int x = 0; x < w; x++) {
            if (c[x] >= 1) continue;
            const uint16_t* r = ra + 2 * x;
            const float least = open((most(r) - black[0]) * scale[0]);
            if (least >= 1 && l.shaken <= 0) continue;
            const int xx = x + tile / 2;
            if (x >= until) {
                const int tx = xx / tile - 1, tx0 = max(tx, 0), tx1 = min(tx + 1, m.columns - 1);
                const int t[4] = {ty0 * m.columns + tx0, ty0 * m.columns + tx1, ty1 * m.columns + tx0, ty1 * m.columns + tx1};
                until = (tx + 2) * tile - tile / 2;
                auto range = [&](const Floats& p) { return max(max(p[t[0]], p[t[1]]), max(p[t[2]], p[t[3]])) - min(min(p[t[0]], p[t[1]]), min(p[t[2]], p[t[3]])); };
                // between tiles that go different ways nothing lies halfway, so there the nearest one decides
                together = range(l.placeX) <= 1 && range(l.placeY) <= 1;
                nearest[0] = t[fy > 0.5f ? 2 : 0];
                nearest[1] = t[fy > 0.5f ? 3 : 1];
                leftX = l.placeX[t[0]] * (1 - fy) + l.placeX[t[2]] * fy;
                leftY = l.placeY[t[0]] * (1 - fy) + l.placeY[t[2]] * fy;
                rightX = l.placeX[t[1]] * (1 - fy) + l.placeX[t[3]] * fy;
                rightY = l.placeY[t[1]] * (1 - fy) + l.placeY[t[3]] * fy;
            }
            const float fx = fade[xx % tile];
            const int near = nearest[fx > 0.5f];
            const float px = clamp(x + (together ? leftX + (rightX - leftX) * fx : l.placeX[near]), 0, w - 1.f), py = clamp(y + (together ? leftY + (rightY - leftY) * fx : l.placeY[near]), 0, h - 1.f);
            const int cx = min((int)px, w - 2), cy = min((int)py, h - 2);
            const uint16_t *p0 = raw + (size_t)2 * cy * width + 2 * cx, *p1 = p0 + 2, *p2 = p0 + 2 * width, *p3 = p2 + 2;
            float ax = px - cx, ay = py - cy;
            // halfway between full and not full lies a false color, so beside a full pixel the nearest one is taken as it is
            if (max(max(most(p0), most(p1)), max(most(p2), most(p3))) >= limit) {
                ax = std::floor(ax + 0.5f);
                ay = std::floor(ay + 0.5f);
            }
            const float w0 = (1 - ax) * (1 - ay), w1 = ax * (1 - ay), w2 = (1 - ax) * ay, w3 = ax * ay;
            float value[4], seen[4], full = 0;
            for (int k = 0; k < 4; k++) {
                value[k] = (p0[at[k]] * w0 + p1[at[k]] * w1 + p2[at[k]] * w2 + p3[at[k]] * w3 - black[k]) * scale[k];
                seen[k] = linear(r, k);
                full += seen[k] >= BLOWN ? 1 : 0;
            }
            // what blew out the reference was at least that bright. Where this frame is much darker, the edge of something may lie
            // beside it, and the brightest block around tells more. If that is dark too, something was in the way that has moved
            // since, and white light is closest to the truth. After a shake it is simply the edge that was smeared
            auto tooDark = [&] {
                float total = 0;
                for (int k = 0; k < 4; k++) if (seen[k] >= BLOWN) total += value[k];
                return full > 0 ? clamp((0.7f - total / full / times) * (1 / 0.15f), 0, 1) : 0;
            };
            const float beside = (full > 0 ? tooDark() : 0) * (l.moved[row + min(x / tile, m.columns - 1)] ? 1 : 1 - l.shaken);
            // the hand shakes differently in every frame, and then an edge never quite agrees. Mixing colors there would paint it, so
            // all four come from this frame, as long as the reference shows something that lies around here
            float share = (1 - c[x]) * l.shaken;
            if (share > 0) {
                float all = 0, own = 0;
                for (int k = 0; k < 4; k++) all += min(seen[k], 1.f), own += min(value[k] / times, 1.f);
                all /= 4;
                if (std::fabs(own / 4 - all) > tolerance(all)) share *= clamp(2 - beyondSeen(l.seen, all, px, py, REACH) / tolerance(all), 0, 1);
            }
            float guessed = 0;
            if (beside > 0) {
                const int mx = min(max((int)(px + 0.5f), 1), w - 2), my = min(max((int)(py + 0.5f), 1), h - 2);
                const uint16_t* best = nullptr;
                float brightest = -1e9f;
                for (int i = 0; i < 9; i++) {
                    const uint16_t* p = raw + (size_t)2 * (my + i / 3 - 1) * width + 2 * (mx + i % 3 - 1);
                    const float v = linear(p, 0) + linear(p, 1) + linear(p, 2) + linear(p, 3);
                    if (v > brightest) brightest = v, best = p;
                }
                for (int k = 0; k < 4; k++) value[k] += (linear(best, k) - value[k]) * beside;
                const float moved = tooDark() * beside;
                guessed = moved * (1 - l.shaken);
                for (int k = 0; k < 4; k++) value[k] += (min(whiteLight[k] * times, 1.f) - value[k]) * moved;
            }
            // beside an edge the two do not show quite the same. The colors the reference still sees then stay, and the blown out ones
            // come from this frame made as bright as those. Taken as they are they would paint a colored line around every lamp
            float apart[4], seenOpen = 0, ownOpen = 0, differs = 0, clash = 0, faintest = 1;
            for (int k = 0; k < 4; k++) {
                const float sees = open(seen[k]);
                seenOpen += sees * seen[k];
                ownOpen += sees * value[k] / times;
                const float off = std::fabs(value[k] / times - seen[k]) / max(seen[k], 0.02f);
                apart[k] = clamp((off - 0.1f) * 10, 0, 1);
                clash = max(clash, sees * clamp((off - 0.3f) * (1 / 0.3f), 0, 1));
                differs = max(differs, sees * apart[k]);
                faintest = min(faintest, seen[k] / whiteLight[k]);
            }
            // where one of them is far from full, the edge itself runs through these four, and the dark ones say nothing about the bright
            differs *= tints * clamp((faintest - 0.35f) * 10, 0, 1);
            const float alike = ownOpen <= 0 ? 1 : 1 + (clamp(seenOpen / ownOpen, 0.125f, 8) - 1) * differs;
            // after a swing of the camera both may show a whole area quite differently. Mixed, their colors would glow, so all four come from this
            // frame, but only where neither has an edge, where the mix really is a stronger color, and not on a guess, see Merge.kt
            if (clash > 0 && least < 1 && share < 1) {
                auto even = [&](const uint16_t* from, int bx, int by) {
                    auto light = [&](int dx, int dy) {
                        const uint16_t* p = from + (size_t)2 * min(max(by + dy, 0), h - 1) * width + 2 * min(max(bx + dx, 0), w - 1);
                        return linear(p, 0) + linear(p, 1) + linear(p, 2) + linear(p, 3);
                    };
                    const float a[] = {light(0, 0), light(-1, 0), light(1, 0), light(0, -1), light(0, 1)};
                    return clamp((*std::min_element(a, a + 5) / max(*std::max_element(a, a + 5), 1e-3f) - 0.6f) * 5, 0, 1);
                };
                float mix[4], own[4], fits = 1;
                for (int k = 0; k < 4; k++) {
                    const float sees = least + (open(seen[k]) - least) * apart[k], alone = (1 - sees) * (seen[k] < BLOWN ? open(value[k]) : 1);
                    own[k] = value[k] / times / whiteLight[k];
                    mix[k] = (alone * value[k] * (seen[k] < BLOWN ? 1 : alike) / times + (1 - alone) * seen[k]) / whiteLight[k];
                    if (seen[k] >= BLOWN) fits = min(fits, clamp((value[k] / times / seen[k] - 1) * 5, 0, 1));
                }
                auto pale = [](const float* a) { return max(*std::min_element(a, a + 4), 0.f) / max(*std::max_element(a, a + 4), 1e-6f); };
                const float glows = clamp((pale(own) - pale(mix)) * 5, 0, 1);
                share += (1 - share) * clash * (1 - least) * tints * glows * fits * (1 - guessed) * min(even(ref.raw.data(), x, y), even(raw, (int)(px + 0.5f), (int)(py + 0.5f)));
            }
            for (int k = 0; k < 4; k++) {
                // where both show the same, all four colors come from one frame, or a small difference in brightness would be a tint
                const float sees = least + (open(seen[k]) - least) * apart[k];
                // what is full here but not in the reference lies elsewhere
                const float alone = (1 - sees) * (seen[k] < BLOWN ? open(value[k]) : 1);
                out[2 * x + at[k]] += ref.worth * ((share * value[k] + (1 - share) * alone * (seen[k] < BLOWN ? value[k] : value[k] * alike)) * l.inverse - (share + (1 - share) * alone) * seen[k] * refInverse);
            }
            const float light = max(here[x], 0.f), kept = (1 - share) * least;
            n[x] += ref.worth * ref.worth * ((1 - kept) * (1 - kept) * (l.altS * light + l.altO) - (1 - kept * kept) * (refS * light + refO));
        }
    }

    template <bool WHOLE>
    void add(const Loaded& l, int xa, int xb, int start, const float* part, const uint16_t* a, const uint16_t* b, const uint16_t* ab, const uint16_t* ag, const uint16_t* rg,
             const float* here, const float* allowed, const float* alone, float* __restrict top, float* __restrict low, float* __restrict wy, int y) {
        const int w = width / 2;
        const float inverse = l.inverse, worth = l.worth, altS = l.altS, altO = l.altO;
        const float blurUnit = blurScale * inverse, blurBlack = blurZero * inverse, altUnit = unit * inverse, refUnit = unit * refInverse, offset = mean4 * (altUnit - refUnit);
        const float s0 = scale[0], s1 = scale[1], s2 = scale[2], s3 = scale[3], z0 = black[0], z1 = black[1], z2 = black[2], z3 = black[3];
        int x = xa;
        if (bracketed) {
            float* __restrict ny = &noise[(size_t)y * w];
            const float* cy = &clear[(size_t)y * w];
            const float always = l.darkest ? 1 : 0;
#if defined(__aarch64__) || defined(__SSE2__)
            const f4 vBlur = splat4(blurUnit), vBlack = splat4(blurBlack), vAlt = splat4(altUnit), vRef = splat4(refUnit), vOff = splat4(offset);
            const f4 vS0 = splat4(s0), vS1 = splat4(s1), vS2 = splat4(s2), vS3 = splat4(s3);
            const f4 vZ0 = splat4(z0), vZ1 = splat4(z1), vZ2 = splat4(z2), vZ3 = splat4(z3);
            const f4 vWorth = splat4(worth), vInv = splat4(inverse), vAltS = splat4(altS), vAltO = splat4(altO), vAlways = splat4(always);
            const f4 zero = splat4(0), oneFive = splat4(1.5f);
            for (; x + 4 <= xb; x += 4) {
                f4 a0, a1, b0, b1;
                bayer4(a + 2 * x, a0, a1);
                bayer4(b + 2 * x, b0, b1);
                const f4 d = sub4(sub4(mul4(u16_4(ab + x), vBlur), vBlack), load4(here + x));
                const f4 e = sub4(sub4(mul4(u16_4(ag + x), vAlt), mul4(u16_4(rg + x), vRef)), vOff);
                const f4 most = max4(max4(a0, a1), max4(b0, b1));
                const f4 opened = clamp4(mul4(sub4(splat4(0.95f), mul4(sub4(most, vZ0), vS0)), splat4(10)), 0, 1);
                f4 trust = clamp4(sub4(oneFive, max4(mul4(mul4(d, d), load4(allowed + x)), mul4(mul4(e, e), load4(alone + x)))), 0, 1);
                // a brighter frame has nothing to say where it is blown out, and none where the reference is and cannot check it
                trust = mul4(trust, min4(max4(opened, vAlways), load4(cy + x)));
                if (!WHOLE) {
                    const float p[4] = {part[x - start], part[x + 1 - start], part[x + 2 - start], part[x + 3 - start]};
                    trust = mul4(trust, load4(p));
                }
                trust = mul4(trust, vWorth);
                store4(wy + x, add4(load4(wy + x), trust));
                store4(ny + x, add4(load4(ny + x), mul4(mul4(trust, trust), add4(mul4(vAltS, max4(load4(here + x), zero)), vAltO))));
                trust = mul4(trust, vInv);
                f4 t0, t1, l0, l1;
                loadBayer8(top + 2 * x, t0, t1);
                loadBayer8(low + 2 * x, l0, l1);
                storeBayer8(top + 2 * x, madd4(t0, trust, mul4(sub4(a0, vZ0), vS0)), madd4(t1, trust, mul4(sub4(a1, vZ1), vS1)));
                storeBayer8(low + 2 * x, madd4(l0, trust, mul4(sub4(b0, vZ2), vS2)), madd4(l1, trust, mul4(sub4(b1, vZ3), vS3)));
            }
#endif
            for (; x < xb; x++) {
                const float d = (float)ab[x] * blurUnit - blurBlack - here[x], e = (float)ag[x] * altUnit - (float)rg[x] * refUnit - offset;
                const float p0 = a[2 * x], p1 = a[2 * x + 1], p2 = b[2 * x], p3 = b[2 * x + 1], most = max(max(p0, p1), max(p2, p3)), share = WHOLE ? 1 : part[x - start];
                const float open = min(max((0.95f - (most - z0) * s0) * 10, 0.f), 1.f);
                float trust = min(max(1.5f - max(d * d * allowed[x], e * e * alone[x]), 0.f), 1.f);
                // a brighter frame has nothing to say where it is blown out, and none where the reference is and cannot check it
                trust *= min(max(open, always), cy[x]);
                trust *= share * worth;
                wy[x] += trust;
                ny[x] += trust * trust * (altS * max(here[x], 0.f) + altO);
                trust *= inverse;
                float v0 = (p0 - z0) * s0, v1 = (p1 - z1) * s1, v2 = (p2 - z2) * s2, v3 = (p3 - z3) * s3;
                top[2 * x] += trust * v0;
                top[2 * x + 1] += trust * v1;
                low[2 * x] += trust * v2;
                low[2 * x + 1] += trust * v3;
            }
        } else {
#if defined(__aarch64__) || defined(__SSE2__)
            const f4 vBlur = splat4(blurUnit), vBlack = splat4(blurBlack), vUnit = splat4(unit);
            const f4 vS0 = splat4(s0), vS1 = splat4(s1), vS2 = splat4(s2), vS3 = splat4(s3);
            const f4 vZ0 = splat4(z0), vZ1 = splat4(z1), vZ2 = splat4(z2), vZ3 = splat4(z3);
            const f4 oneFive = splat4(1.5f);
            for (; x + 4 <= xb; x += 4) {
                f4 a0, a1, b0, b1;
                bayer4(a + 2 * x, a0, a1);
                bayer4(b + 2 * x, b0, b1);
                const f4 d = sub4(sub4(mul4(u16_4(ab + x), vBlur), vBlack), load4(here + x));
                const f4 e = mul4(sub4(u16_4(ag + x), u16_4(rg + x)), vUnit);
                f4 trust = clamp4(sub4(oneFive, max4(mul4(mul4(d, d), load4(allowed + x)), mul4(mul4(e, e), load4(alone + x)))), 0, 1);
                if (!WHOLE) {
                    const float p[4] = {part[x - start], part[x + 1 - start], part[x + 2 - start], part[x + 3 - start]};
                    trust = mul4(trust, load4(p));
                }
                store4(wy + x, add4(load4(wy + x), trust));
                f4 t0, t1, l0, l1;
                loadBayer8(top + 2 * x, t0, t1);
                loadBayer8(low + 2 * x, l0, l1);
                storeBayer8(top + 2 * x, madd4(t0, trust, mul4(sub4(a0, vZ0), vS0)), madd4(t1, trust, mul4(sub4(a1, vZ1), vS1)));
                storeBayer8(low + 2 * x, madd4(l0, trust, mul4(sub4(b0, vZ2), vS2)), madd4(l1, trust, mul4(sub4(b1, vZ3), vS3)));
            }
#endif
            for (; x < xb; x++) {
                const float d = (float)ab[x] * blurUnit - blurBlack - here[x], e = ((float)ag[x] - (float)rg[x]) * unit;
                const float trust = min(max(1.5f - max(d * d * allowed[x], e * e * alone[x]), 0.f), 1.f) * (WHOLE ? 1 : part[x - start]);
                wy[x] += trust;
                top[2 * x] += trust * (a[2 * x] - z0) * s0;
                top[2 * x + 1] += trust * (a[2 * x + 1] - z1) * s1;
                low[2 * x] += trust * (b[2 * x] - z2) * s2;
                low[2 * x + 1] += trust * (b[2 * x + 1] - z3) * s3;
            }
        }
    }

    /** Adds up to [TOGETHER] frames in one walk through the picture, so each part of the sum is fetched once and not once per frame. */
    void combine(const Loaded& ref, const std::vector<Loaded*>& others, bool begin, bool end) {
        const int w = width / 2, h = height / 2;
        parallel(h, BAND, [&](int from, int until) {
            Work rows((size_t)w * 3), allowed(w), alone(w);
            float *up = &rows[0], *here = &rows[w], *down = &rows[(size_t)2 * w];
            hereRow(ref, max(from - 1, 0), up);
            hereRow(ref, from, here);
            for (int y = from; y < until; y++) {
                hereRow(ref, min(y + 1, h - 1), down);
                if (begin) startRow(ref, y, here);
                float doneS = -1, doneO = -1;
                for (const Loaded* l : others) {
                    if (l->altS != doneS || l->altO != doneO) {
                        // frames with the same exposure may differ equally much, so this is worked out once for all of them
                        doneS = l->altS;
                        doneO = l->altO;
                        const float perLight = refS + doneS, still = refO + doneO, steep = SLACK * SLACK;
                        int x = 1;
#if defined(__aarch64__) || defined(__SSE2__)
                        const f4 vLight = splat4(perLight), vStill = splat4(still), vSteep = splat4(steep), vHalf = splat4(0.5f), vSixth = splat4(1 / 6.f), vThird = splat4(1 / 3.f), z = splat4(0);
                        for (; x + 4 <= w - 1; x += 4) {
                            const f4 slope = add4(abs4(sub4(load4(here + x + 1), load4(here + x - 1))), abs4(sub4(load4(down + x), load4(up + x))));
                            const f4 expected = add4(mul4(vLight, max4(load4(here + x), z)), vStill);
                            store4(&allowed[x], div4(vHalf, add4(mul4(expected, vSixth), mul4(vSteep, mul4(slope, slope)))));
                            store4(&alone[x], div4(vThird, expected));
                        }
#endif
                        for (; x < w - 1; x++) {
                            const float slope = std::fabs(here[x + 1] - here[x - 1]) + std::fabs(down[x] - up[x]), expected = perLight * max(here[x], 0.f) + still;
                            allowed[x] = 0.5f / (expected * (1 / 6.f) + steep * slope * slope);
                            alone[x] = (1 / 3.f) / expected;
                        }
                        for (int x : {0, w - 1}) {
                            const float slope = std::fabs(here[min(x + 1, w - 1)] - here[max(x - 1, 0)]) + std::fabs(down[x] - up[x]), expected = perLight * max(here[x], 0.f) + still;
                            allowed[x] = 0.5f / (expected * (1 / 6.f) + steep * slope * slope);
                            alone[x] = (1 / 3.f) / expected;
                        }
                    }
                    addRow(ref, *l, y, here, allowed.data(), alone.data());
                    if (l->darkest) mendRow(ref, *l, y, here);
                }
                if (end) {
                    float *k = weight + (size_t)y * w, *__restrict top = sum + (size_t)2 * y * width, *__restrict low = top + width;
                    int x = 0;
#if defined(__aarch64__) || defined(__SSE2__)
                    const f4 vAnchor = splat4(anchor);
                    for (; x + 4 <= w; x += 4) {
                        const f4 r = div4(vAnchor, load4(k + x));
                        f4 t0, t1, l0, l1;
                        loadBayer8(top + 2 * x, t0, t1);
                        loadBayer8(low + 2 * x, l0, l1);
                        storeBayer8(top + 2 * x, mul4(t0, r), mul4(t1, r));
                        storeBayer8(low + 2 * x, mul4(l0, r), mul4(l1, r));
                    }
#endif
                    for (; x < w; x++) {
                        const float r = anchor / k[x];
                        top[2 * x] *= r;
                        top[2 * x + 1] *= r;
                        low[2 * x] *= r;
                        low[2 * x + 1] *= r;
                    }
                    // from here on a weight means: as clean as this many of the darkest frame
                    if (bracketed) {
                        const float* n = &noise[(size_t)y * w];
                        int i = 0;
#if defined(__aarch64__) || defined(__SSE2__)
                        const f4 vS = splat4(noiseS), vO = splat4(noiseO), z = splat4(0);
                        for (; i + 4 <= w; i += 4) {
                            const f4 ww = load4(k + i);
                            store4(k + i, div4(mul4(mul4(ww, ww), add4(mul4(vS, max4(load4(here + i), z)), vO)), load4(n + i)));
                        }
#endif
                        for (; i < w; i++) k[i] = k[i] * k[i] * (noiseS * max(here[i], 0.f) + noiseO) / n[i];
                    }
                }
                std::swap(up, here);
                std::swap(here, down);
            }
        });
    }

    void run(const std::vector<Frame>& frames, int reference) {
        watch.start();
        const int w = width / 2, h = height / 2;
        float brightest = 1;
        if (bracketed) for (const Frame& f : frames) brightest = max(brightest, f.ratio);
        if (reference < 0) {
            int64_t best = -1;
            for (int i = 0, tried = 0; i < (int)frames.size() && tried < 3; i++) {
                if (bracketed && frames[i].ratio <= 0.9f * brightest) continue;
                tried++;
                int64_t s = sharpness(frames[i]);
                if (s > best) {
                    best = s;
                    reference = i;
                }
            }
        }
        watch.lap("choose");
        for (int i = 0; i < 4; i++) scale[i] = 1 / (white - black[i]);
        for (int i = 0; i < TILE; i++) fade[i] = 0.5f - 0.5f * std::cos((float)M_PI * (i + 0.5f) / TILE);
        const float mean = (black[0] + black[1] + black[2] + black[3]) / 4, size = (float)(1 << spare());
        blurScale = size / (white - mean) / 36;
        blurZero = mean / (white - mean);
        mean4 = 4 * mean / size;
        unit = 1 / (4 * white / size - mean4);
        // all sums are in the light of the darkest frame
        const Frame& r = frames[reference];
        refInverse = bracketed ? 1 / r.ratio : 1;
        refS = (bracketed ? r.noiseS : noiseS) * refInverse;
        refO = (bracketed ? r.noiseO : noiseO) * refInverse * refInverse;
        if (bracketed) {
            noise.resize((size_t)w * h);
            clear.resize(noise.size());
        }
        Loaded ref;
        load(r, ref, brightest);
        ref.worth = worthOf(r);
        if (bracketed) parallel(h, BAND, [&](int from, int until) { clearBand(ref, from, until); });
        if (bracketed) fillSeen(ref.raw, 1, ref.seen);
        watch.lap("load");

        std::vector<int> rest;
        for (int n = 0; n < (int)frames.size(); n++) if (n != reference) rest.push_back(n);
        std::vector<Loaded> held(min((int)rest.size(), TOGETHER));
        size_t at = 0;
        bool begin = true;
        do {
            std::vector<Loaded*> others;
            for (; at < rest.size() && (int)others.size() < TOGETHER; at++) {
                Loaded& l = held[others.size()];
                const Frame& own = frames[rest[at]];
                load(own, l, brightest);
                watch.lap("load");
                l.motion = align(ref.pyramid, l.pyramid);
                l.darkest = bracketed && own.ratio <= 1;
                if (l.darkest) place(ref, l);
                // the darkest frame keeps its own numbers, or its blown out places would no longer read as full
                l.ratio = bracketed ? measuredRatio(ref.gray, l.gray, l, own.ratio * refInverse) / refInverse : 1;
                l.inverse = 1 / l.ratio;
                if (l.darkest) {
                    anchor = l.ratio;
                    fillSeen(l.raw, l.inverse / refInverse, l.seen);
                    compare(ref, l);
                }
                l.altS = bracketed ? own.noiseS / own.ratio : noiseS;
                l.altO = bracketed ? own.noiseO / (own.ratio * own.ratio) : noiseO;
                l.worth = worthOf(own);
                compareColors(ref, l);
                others.push_back(&l);
                watch.lap("align");
            }
            combine(ref, others, begin, at == rest.size());
            watch.lap("add");
            begin = false;
        } while (at < rest.size());
        removeFaintStuck();
    }

    /** As removeFaintStuckPixels() in Merge.kt: in the finished picture there is less noise, so weaker ones stand out as well. */
    void removeFaintStuck() const {
        const int blocks = width / 2 * (height / 2);
        std::mutex guard;
        double all = 0;
        parallel(blocks, 1 << 16, [&](int from, int until) {
            double part = 0;
            for (int i = from; i < until; i += 4096) {
                float some = 0;
                for (int k = i; k < min(until, i + 4096); k++) some += weight[k];
                part += some;
            }
            std::lock_guard<std::mutex> hold(guard);
            all += part;
        });
        const float each = (float)(blocks / all), least = 4 * std::sqrt(noiseO * each);
        std::vector<std::pair<size_t, float>> found;
        parallel(height, 32, [&](int from, int until) {
            std::vector<std::pair<size_t, float>> mine;
            for (int y = max(from, 3); y < min(until, height - 3); y++) {
                const float* a = sum + (size_t)y * width;
                // a quick test for some pixels at once; almost nothing passes it
                for (int start = 3; start < width - 3; start += 64) {
                    const int end = min(start + 64, width - 3);
                    int any = 0;
                    for (int x = start; x < end; x++) any |= (a[x] > least) & (a[x] > 2 * a[x - 2]) & (a[x] > 2 * a[x + 2]);
                    if (any) for (int x = start; x < end; x++) {
                        if (!(a[x] > least && a[x] > 2 * a[x - 2] && a[x] > 2 * a[x + 2])) continue;
                        const auto near = around(x, y, [&](int i, int j) { return sum[(size_t)j * width + i]; });
                        const float same = near.first;
                        if (a[x] > 2 * near.second && a[x] > 2 * same + 4 * std::sqrt((noiseS * max(same, 0.f) + noiseO) * each)) mine.emplace_back((size_t)y * width + x, same);
                    }
                }
            }
            std::lock_guard<std::mutex> hold(guard);
            found.insert(found.end(), mine.begin(), mine.end());
        });
        auto at = [&](int i, int j) { return sum[(size_t)inside(j, height) * width + inside(i, width)]; };
        alongTheEdge([&](int x, int y) {
            const float v = at(x, y);
            if (v <= max(2 * max(at(x - 2, y), at(x + 2, y)), least)) return;
            const auto near = around(x, y, at);
            const float same = near.first;
            if (v > 2 * near.second && v > 2 * same + 4 * std::sqrt((noiseS * max(same, 0.f) + noiseO) * each)) found.emplace_back((size_t)y * width + x, same);
        });
        for (auto& p : found) sum[p.first] = p.second;
        watch.lap("mend");
    }
};

// ---------------------------------------------------------------- develop

static inline float fastLog2(float v) {
    int32_t i;
    memcpy(&i, &v, 4);
    float e = (float)((i >> 23) - 127);
    i = (i & 0x7fffff) | 0x3f800000;
    float m;
    memcpy(&m, &i, 4);
    return e + (m - 1) * (3.11684580f + m * (-3.32792526f + m * (2.60402449f + m * (-1.23507624f + m * (0.31940967f + m * -0.03459521f)))));
}

static inline float fastExp2(float v) {
    v = clamp(v, -120, 120);
    int32_t whole = (int32_t)(v + 128) - 128;
    float t = v - whole, m = 1 + t + t * (t - 1) * (0.30685115f + t * (0.06667901f + t * (0.01086463f + t * 0.00189782f))), scale;
    int32_t bits = (whole + 127) << 23;
    memcpy(&scale, &bits, 4);
    return m * scale;
}

static inline float stops(float v) { return fastLog2(max(v, 2.5e-4f)); }

static const float KNEE = 0.6f;

static float bendFor(float white) {
    if (white <= 1.001f) return 0;
    float low = 1e-4f, high = 1e4f;
    for (int i = 0; i < 60; i++) {
        float a = std::sqrt(low * high);
        ((1 - KNEE) * a < std::log(1 + a * (white - KNEE)) ? low : high) = a;
    }
    return low;
}

static float displayTone(float x, float white, float contrast, float bend) {
    float v = clamp(x, 0, white);
    float rolled = bend == 0 || v <= KNEE ? min(1.f, v / min(white, 1.f)) : KNEE + (1 - KNEE) * std::log(1 + bend * (v - KNEE)) / std::log(1 + bend * (white - KNEE));
    float s = rolled <= 0.0031308f ? 12.92f * rolled : 1.055f * std::pow(rolled, 1 / 2.4f) - 0.055f;
    return clamp(s + (s * s * (3 - 2 * s) - s) * contrast, 0, 1);
}

static const float KEEP = 0.7f, MIDDLE = -2.47f, BRIGHT = -0.515f;  // as in Develop.kt

struct ToneGrid {
    static const int BINS = 17;
    int cell, columns, rows;
    Floats sum, count, skin, sky, places, much, clear;
    ToneGrid(int w, int h, int cell) : cell(cell), columns(w / cell + 3), rows(h / cell + 3), sum(columns * rows * BINS), count(sum.size()) {}

    /** Whether the place at [x] and [y] is night sky, how much is to be done to it and how much light it has. */
    void mark(int x, int y, bool is, float how, float light) {
        if (sky.empty()) for (Floats* a : {&sky, &places, &much, &clear}) a->resize((size_t)columns * rows);
        const size_t i = (size_t)((y + cell / 2) / cell) * columns + (x + cell / 2) / cell;
        sky[i] += is;
        much[i] += how;
        if (is) clear[i] += stops(light);
        places[i] += 1;
    }

    size_t add(int x, int y, float s) {
        int bin = min(max((int)(s + 12.5f), 0), BINS - 1);
        size_t i = ((size_t)((y + cell / 2) / cell) * columns + (x + cell / 2) / cell) * BINS + bin;
        sum[i] += s;
        count[i] += 1;
        return i;
    }

    static Floats blur(const Floats& a, int stride, bool bins) {
        Floats out(a.size());
        for (int i = 0; i < (int)a.size(); i++) {
            float before = (bins ? i % BINS > 0 : i >= stride) ? a[i - stride] : 0;
            float after = (bins ? i % BINS < BINS - 1 : i + stride < (int)a.size()) ? a[i + stride] : 0;
            out[i] = a[i] * 0.5f + (before + after) * 0.25f;
        }
        return out;
    }

    void smooth() {
        for (Floats* a : {&sum, &count, &skin}) if (!a->empty()) {
            for (int stride : {BINS, columns * BINS}) for (int k = 0; k < 2; k++) *a = blur(*a, stride, false);
            *a = blur(*a, 1, true);
        }
        for (Floats* a : {&sky, &places, &much, &clear}) if (!a->empty()) for (int stride : {1, columns}) *a = blur(*a, stride, false);
    }

    /** As decide() in Develop.kt: by how many stops light changes, given its average brightness, how much is skin, how much of the place is sky and the light of that. */
    template <class F> void decide(F change, float usual) {
        float light = 0;
        for (size_t i = 0; i < sum.size(); i++) {
            const bool some = count[i] > 1e-6f;
            const float s = some ? sum[i] / count[i] : (float)(i % BINS) - 12;
            if (i % BINS == 0) light = paleAt(i, usual);
            count[i] += 1e-4f;
            const size_t k = i / BINS;
            const bool above = !sky.empty() && sky[k] > 0;
            sum[i] = change(k, light, s, some && !skin.empty() ? skin[i] / count[i] : 0, above ? min(1.f, 4 * sky[k] / max(places[k], 1e-6f)) * much[k] / sky[k] : 0, above ? clear[k] / max(sky[k], 1e-6f) : 0) * count[i];
        }
    }

    static float besideLamp(float s) {
        const float t = clamp((s + 0.5f) / 1.5f, 0, 1);
        return 1 - t * t * (3 - 2 * t);
    }

    /** As paleAt() in Develop.kt: how light a place is on average, without lamps and without what is far darker than [usual]. */
    float paleAt(size_t from, float usual) const {
        float light = 0, spread = 0, all = 1e-6f;
        for (size_t i = from; i < from + BINS; i++) {
            if (count[i] <= 1e-6f) continue;
            const float s = sum[i] / count[i], t = clamp(s - usual + 2, 0, 1), counts = count[i] * besideLamp(s) * t * t * (3 - 2 * t);
            light += counts * (s - usual);
            spread += counts * (s - usual) * (s - usual);
            all += counts;
        }
        light /= all;
        return usual + light - std::sqrt(max(0.f, spread / all - light * light));
    }

    /** What columns [from] until [until] of a picture row need, already blended between the grid rows above and below. */
    void row(int y, int from, int until, Work& line) const {
        float fy = y / (float)cell;
        int y0 = (int)fy;
        float ay = fy - y0;
        const size_t n = (size_t)columns * BINS, at = (size_t)y0 * n + (size_t)from * BINS;
        const float *s0 = &sum[at], *s1 = s0 + n, *c0 = &count[at], *c1 = c0 + n;
        const int many = (until - from) * BINS;
        line.resize((size_t)2 * many);
        float* __restrict o = line.data();
        for (int i = 0; i < many; i++) {
            o[2 * i] = s0[i] + (s1[i] - s0[i]) * ay;
            o[2 * i + 1] = c0[i] + (c1[i] - c0[i]) * ay;
        }
    }

    /** By how many stops [n] pixels of level [s] change that lie in the same grid column: the weighted sum and the weight. */
    static inline void change(const float* line, int n, const float* s, const float* along, float* __restrict sum, float* __restrict count) {
        typedef float V4 __attribute__((vector_size(16)));
        typedef float V2 __attribute__((vector_size(8)));
        for (int x = 0; x < n; x++) {
            const float fz = clamp(s[x] + 12, 0, BINS - 1.001f);
            const int z = (int)fz;
            V4 p, q;
            memcpy(&p, line + 2 * z, sizeof p);
            memcpy(&q, line + 2 * (z + BINS), sizeof q);
            p += (q - p) * along[x];
            V2 pair[2];
            memcpy(pair, &p, sizeof p);
            pair[0] += (pair[1] - pair[0]) * (fz - z);
            sum[x] = pair[0][0];
            count[x] = pair[0][1];
        }
    }
};

static inline float smoothStep(float from, float to, float x) {
    float t = clamp((x - from) / (to - from), 0, 1);
    return t * t * (3 - 2 * t);
}

// ---------------------------------------------------------------- noise reduction

#ifdef __aarch64__
// The phone's processor can add up eight half-precision numbers at once, which takes half the work of four full ones
#define HALF __attribute__((target("arch=armv8.2-a+fp16")))
typedef __fp16 Half;
static bool hasHalf() {
    static const bool yes = getauxval(AT_HWCAP) & (1 << 10);  // HWCAP_ASIMDHP
    return yes;
}
#endif

/**
 * Averages every pixel with the ones around it that look the same within the expected noise. Works on scaled-up copies
 * with a border that never looks the same, and adds up differences to the pixel, so half precision loses nothing visible.
 */
class Averager {
    static const int PAD = 16;
    static constexpr float SCALE = 64, OUTSIDE = 3e4f, MOST = 1e4f;
    const int w, n, stride, last;
    bool half = false;
    std::vector<uint32_t, Reuse<uint32_t>> store;

    template <class T>
    T* row(int plane, int y) { return (T*)store.data() + ((size_t)plane * n + y % n) * stride + PAD; }

    // T is the number type and V sixteen bytes of them. COLOR compares all three planes and averages the last two;
    // otherwise plane 0 is compared and plane 1 averaged.
    template <class T, class V, bool COLOR, int RADIUS>
    __attribute__((always_inline)) inline void run(int y, const T* limit, T* const* change) {
        const int lanes = sizeof(V) / sizeof(T), y0 = max(0, y - RADIUS), rows = min(last, y + RADIUS) - y0 + 1;
        auto load = [](const T* p) __attribute__((always_inline)) { V v; memcpy(&v, p, sizeof(V)); return v; };
        const T *a = row<T>(0, y), *b = row<T>(1, y), *c = COLOR ? row<T>(2, y) : nullptr;
        const V zero = V{}, one = zero + (T)1;
        const T *as[2 * RADIUS + 1], *bs[2 * RADIUS + 1], *cs[2 * RADIUS + 1];
        for (int j = 0; j < rows; j++) {
            as[j] = row<T>(0, y0 + j);
            bs[j] = row<T>(1, y0 + j);
            cs[j] = COLOR ? row<T>(2, y0 + j) : nullptr;
        }
        for (int x = 0; x < w; x += lanes) {
            const V ha = load(a + x), hb = load(b + x), hc = COLOR ? load(c + x) : zero, most = load(limit + x);
            V count = zero, sb = zero, sc = zero;
            for (int j = 0; j < rows; j++) {
                const T *pa = as[j] + x, *pb = bs[j] + x, *pc = COLOR ? cs[j] + x : nullptr;
#pragma clang loop unroll(full)
                for (int i = -RADIUS; i <= RADIUS; i++) {
                    V da = load(pa + i) - ha, db = load(pb + i) - hb, dc = zero, d = da * da;
                    if (COLOR) {
                        dc = load(pc + i) - hc;
                        d += db * db + dc * dc;
                    }
                    V t = one - d * most;
                    t = t > zero ? t : zero;
                    count += t;
                    sb += db * t;
                    if (COLOR) sc += dc * t;
                }
            }
            sb /= count;
            memcpy(change[0] + x, &sb, sizeof(V));
            if (COLOR) {
                sc /= count;
                memcpy(change[1] + x, &sc, sizeof(V));
            }
        }
    }

    typedef float V4 __attribute__((vector_size(16)));
    Work lines;

    template <class T, class V, bool COLOR, int RADIUS>
    __attribute__((always_inline)) inline void whole(int y, const float* limit, float* const* change) {
        T* work = (T*)lines.data();
        T* parts[] = {work + stride, work + 2 * stride};
        for (int x = 0; x < w; x++) work[x] = (T)min(limit[x] * (1 / (SCALE * SCALE)), sizeof(T) == 2 ? MOST : 1e20f);
        run<T, V, COLOR, RADIUS>(y, work, parts);
        for (int k = 0; k < (COLOR ? 2 : 1); k++) for (int x = 0; x < w; x++) change[k][x] = (float)parts[k][x] * (1 / SCALE);
    }

    template <class T>
    __attribute__((always_inline)) inline void fillAs(int plane, int y, const float* from) {
        T* o = row<T>(plane, y);
        const T outside = plane == 0 ? (T)OUTSIDE : (T)0;
        for (int x = 0; x < PAD; x++) o[x - PAD] = o[w + x] = outside;
        for (int x = 0; x < w; x++) o[x] = (T)(from[x] * SCALE);
    }

#ifdef __aarch64__
    typedef Half V8 __attribute__((vector_size(16)));
    HALF void fillHalf(int plane, int y, const float* from) { fillAs<Half>(plane, y, from); }
    HALF void lumaHalf(int y, const float* limit, float* const* change) { whole<Half, V8, false, 3>(y, limit, change); }
    HALF void colorHalf(int y, const float* limit, float* const* change) { whole<Half, V8, true, 4>(y, limit, change); }
#endif

public:
    /** Remembers the [n] rows filled last, of a picture that ends at row [last]. [exact] for tiny differences. */
    Averager(int w, int n, int planes, int last, bool exact = false) : w(w), n(n), stride(w + 2 * PAD), last(last), lines((size_t)3 * (w + 2 * PAD)) {
#ifdef __aarch64__
        half = !exact && hasHalf();
#endif
        store.resize(((size_t)planes * n * stride) / (half ? 2 : 1) + 1);
    }

    /** Hands over a row of a plane. Rows must be filled before they are averaged. */
    void fill(int plane, int y, const float* from) {
#ifdef __aarch64__
        if (half) return fillHalf(plane, y, from);
#endif
        fillAs<float>(plane, y, from);
    }

    void luma(int y, const float* limit, float* const* change) {
#ifdef __aarch64__
        if (half) return lumaHalf(y, limit, change);
#endif
        whole<float, V4, false, 3>(y, limit, change);
    }

    void color(int y, const float* limit, float* const* change) {
#ifdef __aarch64__
        if (half) return colorHalf(y, limit, change);
#endif
        whole<float, V4, true, 4>(y, limit, change);
    }
};

struct Develop {
    int w, h;
    const float *image, *weights;  // weights may be null
    float frames;
    int cfa[4], plane[4];
    float wb[4], matrix[9], noiseS, noiseO;
    int mapColumns = 0, mapRows = 0;
    const float* map = nullptr;
    float gain, localTone, denoise, contrast, automatic, asked, spotX = -1, spotY = -1;
    float face[4] = {0, 0, 0, 0};  // left, top, right and bottom, 0 to 1. Empty when there is none
    float counted = 1;  // what part of the brightest light counts for the room, see DevelopParams
    float dim = 0;  // how dim the place is as far as the camera can tell, see dimFor() in Develop.kt
    float measured = 0;  // the exposure the camera measured, in seconds times ISO
    int rotation = 0;    // degrees clockwise until the picture stands upright
    bool fixed = false;  // the exposure was set by hand and stays as it is
    float forShade = 0;  // how many of the asked stops are not for a face that is light enough, see DevelopParams
    float warm = 1;      // how much of a lamp's warmth was kept, see DevelopParams
    int32_t* out;

    static constexpr int MARGIN = 12, TONES = 8192, AROUND = 6;
    // A photo is developed in columns, a few rows at a time, so everything it works on stays in the processor's cache. Fetching
    // from main memory takes many times longer than the math does, and costs more power. The side margin covers every filter,
    // so the seams do not show.
#ifndef TILE_WIDTH
#define TILE_WIDTH 192
#endif
    static constexpr int SIDE = 16, WIDTH = TILE_WIDTH, HEIGHT = 512, SLAB = 2;
    float noiseGain, white, blackPoint = 0;

    float lift = 0, squeeze = 0, boost = 1, crisp = 0, whiteStops = 0;

    float shade = 4;  // how many stops below middle grey the shade of this scene ends

    float extra = 0;  // how much more than a normal photo HDR lifts the shade

    /** By how many stops local tone changes light that measures [base] stops, see pull() in Develop.kt. */
    float pulled(float base) const { return pulled(base, lift, extra); }

    float pulled(float base, float lift, float extra) const {
        const float away = MIDDLE - base;
        return away > 0 ? helped(away, shade) * lift + max(0.f, min(away, shade * (1 - (away - shade)))) * extra : away * squeeze;
    }

    /** As in Develop.kt: what is darker than the shade of the scene gets less and less help. */
    static inline float helped(float away, float shade) { return max(0.f, min(away, shade + 0.45f * (shade - away))); }

    /** The light the lens spreads over the picture, times [gain]: one number per node of the tone grid. See Haze in Develop.kt. */
    std::vector<float> haze;
    int hazeColumns = 0, hazeCell = 1;
    std::vector<float> nearLamp;      // how much every node belongs to the surroundings of a lamp, see Haze in Develop.kt. Empty when none does
    float hazeLamp = 0;               // 1 where the haze comes from a small lamp, 0 from a window
    float hazeRed = 0, hazeBlue = 0;  // how much more of these than green it has, as a share of its light

    float towardRed = 0, towardBlue = 0, daylight = 0, usualLean = 0, strongestHaze = 1;  // which way daylight leans right beside a window, see Haze in Develop.kt. [daylight] is how sure that is, 0 without one

    std::vector<float> skinNear;  // how much skin of a known person is around every node, see Cooler in Develop.kt. Empty when none is to be cooled
    float skinWarmth = 1, skinRed = 0, skinBlue = 0, coolRed = 0, coolBlue = 0;

    /** Whether any skin to be cooled lies in this row between [left] and [right]. Most of a picture has none. */
    bool skinIn(int row, int left, int right) const {
        const float* a = &skinNear[(size_t)(row / hazeCell) * hazeColumns];
        for (int c = left / hazeCell; c <= (right - 1) / hazeCell + 1; c++) if (a[c] > 0.01f || a[c + hazeColumns] > 0.01f) return true;
        return false;
    }

    std::vector<float> close;  // how close every node is to the lamps, 1 at most
    float glare = 0;           // by how many stops what is right beside them comes down at most
    float usual = 0;           // how light the pale places a bit further out are, in stops

    /** As Haze.glareAt in Develop.kt. */
    float glareAt(size_t node, float light) const { return min(glare * close[node], max(0.f, light - usual)); }

    /** 0 around a known face, 1 away from it, for one node. As Haze.awayFrom in Develop.kt. */
    float awayFromFace(size_t node) const {
        if (face[2] <= face[0]) return 1;
        const float x = node % hazeColumns * hazeCell / (float)w, y = node / hazeColumns * hazeCell / (float)h;
        return smoothStep(0.5f, 1.5f, max(max(face[0] - x, x - face[2]) / (face[2] - face[0]), max(face[1] - y, y - face[3]) / (face[3] - face[1])));
    }

    /** One row of [nodes] for the pixels from [left] on, [every] apart. */
    void hazeRow(const std::vector<float>& nodes, int y, int left, int n, int every, float* __restrict o) const {
        const int g = y / hazeCell;
        const float ay = (float)y / hazeCell - g, *a = &nodes[(size_t)g * hazeColumns], *b = a + hazeColumns;
        for (int x = 0; x < n;) {
            const int c = (left + x * every) / hazeCell, end = min(n, ((c + 1) * hazeCell - left + every - 1) / every);
            const float from = a[c] + (b[c] - a[c]) * ay, to = a[c + 1] + (b[c + 1] - a[c + 1]) * ay, slope = (to - from) / hazeCell, start = from + slope * (float)(left - c * hazeCell), step = slope * every;
            for (int i = x; i < end; i++) o[i] = start + step * (float)i;
            x = end;
        }
    }

    /** Finds the haze in the [light] of every fourth pixel and takes it out there. As Haze in Develop.kt. */
    void findHaze(const Work& light, const Work& reds, const Work& blues, int rows, int columns, int cell) {
        const int wide = w / cell + 3, high = h / cell + 3;
        const size_t all = (size_t)wide * high;
        hazeColumns = wide;
        hazeCell = cell;
        double sum = 0;
        for (int row = 0; row < rows; row++) {
            const float* p = &light[(size_t)row * columns];
            float line = 0;
            for (int c = 0; c < columns; c++) line += p[c];
            sum += line;
        }
        const float average = (float)(sum / ((double)rows * columns)), lamp = max(1.5f, 6 * average);
        std::vector<float> near(all), count(all), old(all);
        for (int row = 0; row < rows; row++) {
            const size_t line = (size_t)((4 * row + cell / 2) / cell) * wide;
            const float* p = &light[(size_t)row * columns];
            for (int c = 0; c < columns;) {
                const int node = (4 * c + cell / 2) / cell, end = min(columns, ((node + 1) * cell - cell / 2 + 3) / 4);
                float over = 0;
                for (int i = c; i < end; i++) over += max(p[i] - lamp, 0.f);
                near[line + node] += over;
                count[line + node] += (float)(end - c);
                c = end;
            }
        }
        double above = 0;
        for (float v : near) above += v;
        for (int y = 0; y < high; y++) for (int x = 0; x < wide; x++) {
            const size_t i = (size_t)y * wide + x;
            near[i] = count[i] > 0 ? near[i] / count[i] : count[(size_t)y * wide] > 0 ? near[i - 1] : near[i - wide];
        }
        auto soften = [&](std::vector<float>& a, int times) {
            while (times--) {
                old = a;
                for (int y = 0; y < high; y++) {
                    const float* p = &old[(size_t)y * wide];
                    float* __restrict o = &a[(size_t)y * wide];
                    o[0] = p[0] * 0.75f + p[1] * 0.25f;
                    for (int x = 1; x < wide - 1; x++) o[x] = p[x] * 0.5f + (p[x - 1] + p[x + 1]) * 0.25f;
                    o[wide - 1] = p[wide - 1] * 0.75f + p[wide - 2] * 0.25f;
                }
                old = a;
                for (int y = 0; y < high; y++) {
                    const float *p = &old[(size_t)y * wide], *up = y > 0 ? p - wide : p, *down = y < high - 1 ? p + wide : p;
                    float* __restrict o = &a[(size_t)y * wide];
                    for (int x = 0; x < wide; x++) o[x] = p[x] * 0.5f + (up[x] + down[x]) * 0.25f;
                }
            }
        };
        const float size = min(1.f, (float)(above / ((double)rows * columns)) / (0.01f * average)) * average;
        if (size > 0) {
            soften(near, 5);
            close = near;
            soften(near, 13);
            std::vector<float> far = near;
            soften(far, 50);
            const float closest = *std::max_element(close.begin(), close.end()), nearest = *std::max_element(near.begin(), near.end()), farthest = *std::max_element(far.begin(), far.end());
            for (float& v : close) v /= closest;
            for (size_t i = 0; i < all; i++) near[i] = size * (0.5f * close[i] + 0.3f * near[i] / nearest + 0.2f * far[i] / farthest);
        }
        // every ninth of them is enough to tell how much there is
        const int few = (columns + 2) / 3, lines = (rows + 2) / 3;
        Work seen((size_t)few * lines), veil(few);
        for (int row = 0; row < lines; row++) for (int c = 0; c < few; c++) seen[(size_t)row * few + c] = max(light[(size_t)3 * row * columns + 3 * c], 1e-6f);
        const int steps = size > 0 ? 7 : 1;
        std::vector<std::vector<float>> tries(steps, std::vector<float>(all));
        std::vector<float> explained(steps), counted(steps);
        for (int strength = 0; strength < steps; strength++) {
            std::vector<float>& tried = tries[strength];
            const float more = (float)(1 << strength >> 1) * 2;
            for (size_t i = 0; i < all; i++) tried[i] = average + more * near[i];
            int shares[128] = {}, left = few * lines / 100, bin = 0;
            for (int row = 0; row < lines; row++) {
                const float* p = &seen[(size_t)row * few];
                hazeRow(tried, 12 * row, 0, few, 12, veil.data());
                for (int c = 0; c < few; c++) veil[c] = clamp((fastLog2(p[c] / veil[c]) + 12) * 8, 0, 127);
                for (int c = 0; c < few; c++) shares[(int)veil[c]]++;
            }
            while (bin < 127 && left >= shares[bin]) left -= shares[bin++];
            const float share = std::exp2((bin + left / max(1.f, (float)shares[bin])) / 8 - 12), k = 0.85f * max(0.f, min(share, 0.16f - share));
            for (float& v : tried) v *= k;
            for (int row = 0; row < lines; row++) {
                const float* p = &seen[(size_t)row * few];
                hazeRow(tried, 12 * row, 0, few, 12, veil.data());
                float line = 0;
                for (int c = 0; c < few; c++) line += min(1.f, veil[c] / p[c]);
                explained[strength] += line;
            }
        }
        // How far the places beside the lamps and further out count, as in beyond() in Develop.kt. It is the same for every strength
        Work beside(size > 0 ? seen.size() : 0), further(beside.size());
        if (size > 0) for (int row = 0; row < lines; row++) {
            const float* p = &seen[(size_t)row * few];
            float *__restrict a = &beside[(size_t)row * few], *__restrict b = &further[(size_t)row * few];
            hazeRow(close, 12 * row, 0, few, 12, veil.data());
            for (int c = 0; c < few; c++) {
                const float counts = 1 - smoothStep(0.7f, 2, p[c]);
                a[c] = counts * smoothStep(0.2f, 0.5f, veil[c]);
                b[c] = counts * smoothStep(0.002f, 0.01f, veil[c]) * (1 - smoothStep(0.05f, 0.15f, veil[c]));
            }
        }
        auto beyond = [&](const std::vector<float>& taken) {
            float near[128] = {}, far[128] = {};
            for (int row = 0; row < lines; row++) {
                const float *p = &seen[(size_t)row * few], *a = &beside[(size_t)row * few], *b = &further[(size_t)row * few];
                hazeRow(taken, 12 * row, 0, few, 12, veil.data());
                for (int c = 0; c < few; c++) veil[c] = clamp((fastLog2(max(p[c] - veil[c], 2.5e-4f)) + 12) * 8, 0, 127);
                for (int c = 0; c < few; c++) {
                    near[(int)veil[c]] += a[c];
                    far[(int)veil[c]] += b[c];
                }
            }
            auto pale = [](const float* of, float share) {
                float left = 0;
                for (int i = 0; i < 128; i++) left += of[i];
                left *= share;
                if (left <= 0) return 0.f;
                int bin = 0;
                while (bin < 127 && left >= of[bin]) left -= of[bin++];
                return (bin + left / max(of[bin], 1e-6f)) / 8 - 12;
            };
            usual = pale(far, 0.6f);
            return pale(near, 0.2f) - usual;
        };
        float best = 0, summed = 0, held = 0, hoped = 0;
        const float before = size > 0 ? beyond(tries[0]) : 0;
        for (int i = 0; i < steps; i++) {
            const float after = i == 0 ? before : beyond(tries[i]);
            counted[i] = i == 0 ? 1 : smoothStep(0.1f, 0.5f, after + max(0.f, 1 - 2 * (before - after)));
            if (counted[i] > 0) held = max(held, explained[i]);
            hoped = max(hoped, explained[i]);
        }
        // Dark things in the glow tell how much a lamp spreads. A pale ceiling with dark only far away does not.
        std::vector<float> glowNear;
        float nearMost = 1e-6f;
        for (float v : near) nearMost = max(nearMost, v);
        for (int y = 0; y < rows; y += 3) for (int x = 0; x < columns; x += 3) {
            const int node = (y * 4 + cell / 2) / cell * wide + (x * 4 + cell / 2) / cell;
            if (near[node] > 0.05f * nearMost) glowNear.push_back(light[(size_t)y * columns + x]);
        }
        auto pct = [](std::vector<float>& a, float p) {
            if (a.empty()) return 0.f;
            const size_t i = (size_t)((a.size() - 1) * p);
            std::nth_element(a.begin(), a.begin() + i, a.end());
            return a[i];
        };
        const bool proven = glowNear.size() > 8 && pct(glowNear, 0.02f) < 0.35f * pct(glowNear, 0.5f);
        if (proven && hoped > held * 1.2f) for (int i = 0; i < steps; i++) if (explained[i] >= hoped * 0.95f) counted[i] = max(counted[i], 1.f);
        for (int i = 0; i < steps; i++) if (counted[i] > 0) best = max(best, explained[i]);
        for (int i = 0; i < steps; i++) {
            const float t = max(0.f, 1 - (best - explained[i]) / max(0.05f * best, 1e-6f));
            summed += counted[i] *= t * t;
        }
        haze = tries[0];
        if (summed > 0) for (size_t i = 0; i < all; i++) {
            float v = 0;
            for (int k = 0; k < steps; k++) v += counted[k] * tries[k][i];
            haze[i] = v / summed;
        }
        if (size <= 0) return;
        // less of it is taken out when little of the picture tells how strong it is, as Haze.trust in Develop.kt
        float mostly = 0;
        for (int row = 0; row < lines; row++) {
            const float* p = &seen[(size_t)row * few];
            hazeRow(haze, 12 * row, 0, few, 12, veil.data());
            float line = 0;
            for (int c = 0; c < few; c++) line += smoothStep(0.3f, 0.7f, veil[c] / p[c]);
            mostly += line;
        }
        const float plain = summed > 0 ? counted[0] / summed : 1;
        hazeLamp = (1 - plain) * (1 - smoothStep(0.06f, 0.13f, mostly / (few * lines)));
        for (size_t i = 0; i < all; i++) haze[i] *= 1 - 0.5f * hazeLamp * smoothStep(0.02f, 0.1f, close[i]) * awayFromFace(i);
        // its color, seen where there is little else, as Haze.color in Develop.kt
        const float lit = size / average, TINT = 0.6f;
        if (plain < 1) {
            nearLamp.resize(all);
            const float strongest = max(*std::max_element(haze.begin(), haze.end()), 1e-6f);
            for (size_t i = 0; i < all; i++) nearLamp[i] = (1 - plain) * lit * clamp(12 * haze[i] / strongest - 0.6f, 0, 1) * awayFromFace(i);
        }
        const int side = max(1, cell / 8), down = rows / side, over = columns / side;
        float hazy = 0, r = 0, b = 0, nearHaze = 0, nearRed = 0, nearBlue = 0, around[4] = {};
        strongestHaze = max(*std::max_element(haze.begin(), haze.end()), 1e-6f);
        Work middle(over);
        for (int y = 0; y < down; y++) {
            hazeRow(haze, (2 * (y * side) + side - 1) * 2, (side - 1) * 2, over, 4 * side, middle.data());
            float sumV = 0, sumR = 0, sumB = 0, nearV = 0, nearR = 0, nearB = 0, some[4] = {};
            for (int x = 0; x < over; x++) {
                float whole = 1e-6f, red = 0, blue = 0;
                for (int j = 0; j < side; j++) {
                    const size_t line = (size_t)(y * side + j) * columns + x * side;
                    for (int i = 0; i < side; i++) {
                        whole += light[line + i];
                        red += reds[line + i];
                        blue += blues[line + i];
                    }
                }
                const float v = middle[x] * side * side, sure = smoothStep(0.4f, 0.8f, v / whole);
                sumV += sure * v;
                sumR += sure * red;
                sumB += sure * blue;
                const float beside = smoothStep(0.4f, 0.8f, 1.5f * v / whole) * smoothStep(0.1f, 0.3f, v / (side * side * strongestHaze));
                nearV += beside * whole;
                nearR += beside * red;
                nearB += beside * blue;
                const float place = v / (side * side * strongestHaze), further = smoothStep(0.02f, 0.04f, place) * (1 - smoothStep(0.06f, 0.1f, place)) * (1 - smoothStep(0.7f, 2, whole / (side * side)));
                some[0] += further * max(0.f, whole - v);
                some[1] += further * red;
                some[2] += further * blue;
                some[3] += further * v;
            }
            for (int k = 0; k < 4; k++) around[k] += some[k];
            nearHaze += nearV;
            nearRed += nearR;
            nearBlue += nearB;
            hazy += sumV;
            r += sumR;
            b += sumB;
        }
        if (nearHaze > 0) {
            const float size = std::hypot(nearRed, nearBlue) / nearHaze;
            daylight = (1 - hazeLamp) * min(1.f, lit) * smoothStep(0.05f, 0.12f, size) * smoothStep(0, 0.1f, (nearBlue - nearRed) / nearHaze);
            towardRed = nearRed / nearHaze / max(size, 1e-6f);
            towardBlue = nearBlue / nearHaze / max(size, 1e-6f);
        }
        // how much of the light around the lamps is haze, as Haze.glare in Develop.kt
        Work closeness(few);
        float lost = 0, left = 0;
        for (int row = 0; row < lines; row++) {
            const float* p = &light[(size_t)3 * row * columns];
            hazeRow(haze, 12 * row, 0, few, 12, veil.data());
            hazeRow(close, 12 * row, 0, few, 12, closeness.data());
            float sumV = 0, sumL = 0;
            for (int c = 0; c < few; c++) {
                const float counts = closeness[c] * (1 - smoothStep(0.7f, 2, p[3 * c]));
                sumV += counts * veil[c];
                sumL += counts * max(0.f, p[3 * c] - veil[c]);
            }
            lost += sumV;
            left += sumL;
        }
        glare = left <= 0 ? 0 : min(2.4f, 4 * lost / left);
        beyond(haze);
        if (hazy <= 0) return;
        const float known = lit * min(1.f, hazy / (0.001f * *std::max_element(haze.begin(), haze.end()) * down * side * over * side));
        hazeRed = known * clamp(r / hazy, -TINT, TINT);
        hazeBlue = known * clamp(b / hazy, -TINT, TINT);
        usualLean = max(0.f, (around[1] - hazeRed * around[3]) * towardRed + (around[2] - hazeBlue * around[3]) * towardBlue) / max(around[0], 1e-6f);
    }

    /** The night sky, as Sky.kt. */
    struct Sky {
        static constexpr int CELL = 16, EACH = CELL / 4, REACH = 3;
        int columns, rows, wide, high;
        float share = 0, level = 0, rough = 0;
        std::vector<char> found;
        std::vector<float> much, clear;     // as in Sky.kt
        std::vector<float> inside, maps[3];  // one more cell around the picture

        static int centre(int cell) { return cell * CELL + CELL / 2; }
        static float smoothly(float from, float to, float x) {
            const float t = clamp((x - from) / (to - from), 0, 1);
            return t * t * (3 - 2 * t);
        }

        template <class F> void near(int cx, int cy, F use) const {
            for (int y = max(0, cy - REACH); y <= min(rows - 1, cy + REACH); y++) for (int x = max(0, cx - REACH); x <= min(columns - 1, cx + REACH); x++) use((size_t)y * columns + x);
        }

        template <class N, class V>
        Sky(const Work& light, const Work& red, const Work& blue, int across, int down, float unit, int rotation, N noise, V veil)
            : columns(max(1, across / EACH)), rows(max(1, down / EACH)), wide(across * 4 / CELL + 4), high(down * 4 / CELL + 4), found((size_t)columns * rows) {
            const Work* from[] = {&light, &red, &blue};
            std::vector<float> cells[3];
            auto sample = [&](int cx, int cy, int i, int j) { return (size_t)min(cy * EACH + j, down - 1) * across + min(cx * EACH + i, across - 1); };
            for (int m = 0; m < 3; m++) {
                cells[m].resize(found.size());
                for (int y = 0; y < rows; y++) for (int x = 0; x < columns; x++) {
                    float sum = 0;
                    for (int j = 0; j < EACH; j++) for (int i = 0; i < EACH; i++) sum += (*from[m])[sample(x, y, i, j)];
                    cells[m][(size_t)y * columns + x] = sum / (EACH * EACH);
                }
            }
            std::vector<char> even(found.size());
            for (int y = 0; y < rows; y++) for (int x = 0; x < columns; x++) {
                float sum = 0, squares = 0;
                int n = 0;
                near(x, y, [&](size_t k) {
                    sum += cells[0][k];
                    squares += cells[0][k] * cells[0][k];
                    n++;
                });
                const float middle = sum / n;
                even[(size_t)y * columns + x] = middle < 150e-6f * unit && squares / n - middle * middle < 0.12f * 0.12f * middle * middle + 2 * noise(centre(x), centre(y), middle);
            }
            std::vector<int> open;
            auto reach = [&](int x, int y) {
                if (x < 0 || x >= columns || y < 0 || y >= rows) return;
                const int c = y * columns + x;
                if (!even[c] || found[c]) return;
                found[c] = 1;
                open.push_back(c);
            };
            if (rotation == 90 || rotation == 270) for (int y = 0; y < rows; y++) reach(rotation == 90 ? 0 : columns - 1, y);
            else for (int x = 0; x < columns; x++) reach(x, rotation == 180 ? rows - 1 : 0);
            const std::vector<int> upper = open;
            while (!open.empty()) {
                const int x = open.back() % columns, y = open.back() / columns;
                open.pop_back();
                reach(x - 1, y);
                reach(x + 1, y);
                reach(x, y - 1);
                reach(x, y + 1);
            }
            std::vector<float> apart;
            auto middle = [&] {
                std::nth_element(apart.begin(), apart.begin() + apart.size() / 2, apart.end());
                const float v = apart[apart.size() / 2];
                apart.clear();
                return v;
            };
            for (size_t c = 0; c < found.size(); c++) if (found[c]) apart.push_back(cells[0][c]);
            if (apart.empty()) return;
            // what is darker stands before the sky, and what looks like it beside it belongs to it
            float usual = middle();
            for (int c : upper) apart.push_back(cells[0][c]);
            usual = min(usual, middle());
            for (size_t c = 0; c < found.size(); c++) if (cells[0][c] < 0.6f * usual) found[c] = 0;
            const std::vector<char> sure = found;
            for (int y = 0; y < rows; y++) for (int x = 0; x < columns; x++) {
                const size_t c = (size_t)y * columns + x;
                if (sure[c]) continue;
                float sum = 0;
                int n = 0;
                near(x, y, [&](size_t k) {
                    if (!sure[k]) return;
                    sum += cells[0][k];
                    n++;
                });
                found[c] = n > 0 && std::fabs(cells[0][c] - sum / n) < 0.12f * sum / n;
            }
            much.resize(found.size());
            clear.resize(found.size());
            size_t many = 0;
            for (int y = 0; y < rows; y++) for (int x = 0; x < columns; x++) {
                const size_t c = (size_t)y * columns + x;
                if (!found[c]) continue;
                many++;
                clear[c] = max(0.f, cells[0][c] - veil(centre(x), centre(y)));
                much[c] = 1 - smoothly(-4.06f, -2.74f, stops(cells[0][c] / unit * 1e3f));
                float squares = 0;
                for (int j = 0; j < EACH; j++) for (int i = 0; i < EACH; i++) {
                    const float v = light[sample(x, y, i, j)] - cells[0][c];
                    squares += v * v;
                }
                apart.push_back(squares / (EACH * EACH));
            }
            share = (float)many / found.size();
            if (many == 0) return;
            rough = middle();
            for (size_t c = 0; c < found.size(); c++) if (found[c]) apart.push_back(clear[c]);
            level = stops(middle());
            inside.resize((size_t)wide * high);
            for (auto& m : maps) m.resize(inside.size());
            for (int y = 0; y < high; y++) for (int x = 0; x < wide; x++) {
                const int cx = min(max(x - 1, 0), columns - 1), cy = min(max(y - 1, 0), rows - 1);
                const size_t i = (size_t)y * wide + x;
                bool well = true;
                for (int j = max(0, cy - 1); j <= min(rows - 1, cy + 1); j++) for (int k = max(0, cx - 1); k <= min(columns - 1, cx + 1); k++) well = well && found[(size_t)j * columns + k];
                inside[i] = well ? much[(size_t)cy * columns + cx] : 0;
                int n = 0;
                near(cx, cy, [&](size_t k) {
                    if (!found[k]) return;
                    for (int m = 0; m < 3; m++) maps[m][i] += cells[m][k];
                    n++;
                });
                for (auto& m : maps) m[i] /= max(n, 1);
            }
        }

        std::vector<float> smooth;  // as [inside], in blocks of 8x8 and without what stands before the sky
        int narrow = 0;

        /** As leaveOut() in Sky.kt. */
        void leaveOut(const Floats& blocks, int across, int down, float gain) {
            std::vector<float> here(blocks.size()), stands(blocks.size()), look(across), all;
            for (int y = 0; y < down; y++) {
                float *o = &here[(size_t)y * across], *t = &stands[(size_t)y * across];
                spots(inside, wide, CELL, y * 8 + 4, across, o);
                spots(maps[0], wide, CELL, y * 8 + 4, across, look.data());
                for (int x = 0; x < across; x++) {
                    const float d = blocks[(size_t)y * across + x] * gain - look[x];
                    t[x] = o[x] == 0 ? 0 : d * d;
                    if (o[x] > 0.99f) all.push_back(t[x]);
                }
            }
            if (!all.empty()) std::nth_element(all.begin(), all.begin() + all.size() / 2, all.end());
            const float noise = (all.empty() ? 0 : all[all.size() / 2] / 0.455f) + 1e-12f;
            for (float& t : stands) t = smoothly(9, 22.5f, t / noise);
            narrow = across + 3;
            smooth.resize((size_t)narrow * (down + 3));
            for (int row = 0; row < down + 3; row++) for (int c = 0; c < narrow; c++) {
                const int x = min(max(c - 1, 0), across - 1), y = min(max(row - 1, 0), down - 1);
                float most = 0;
                for (int j = max(0, y - 1); j <= min(down - 1, y + 1); j++) for (int k = max(0, x - 1); k <= min(across - 1, x + 1); k++) most = max(most, stands[(size_t)j * across + k]);
                smooth[(size_t)row * narrow + c] = here[(size_t)y * across + x] * (1 - most);
            }
        }

        /** A map at the middle of [n] blocks of 8x8 pixels. */
        static void spots(const std::vector<float>& map, int wide, int cell, int y, int n, float* __restrict o) {
            const int g = (y + cell / 2) / cell;
            const float ay = (y + cell / 2) / (float)cell - g, *a = &map[(size_t)g * wide], *b = a + wide;
            for (int i = 0; i < n; i++) {
                const int x = i * 8 + 4 + cell / 2, c = x / cell;
                const float from = a[c] + (b[c] - a[c]) * ay, to = a[c + 1] + (b[c + 1] - a[c + 1]) * ay;
                o[i] = from + (to - from) * (x / (float)cell - c);
            }
        }

        /** One row of a map for [n] pixels from [left] on. */
        template <int CELL> static void row(const std::vector<float>& map, int wide, int y, int left, int n, float* __restrict o) {
            const int g = (y + CELL / 2) / CELL;
            const float ay = (y + CELL / 2) / (float)CELL - g, *a = &map[(size_t)g * wide], *b = a + wide;
            for (int x = 0; x < n;) {
                const int c = (left + x + CELL / 2) / CELL, end = min(n, (c + 1) * CELL - CELL / 2 - left);
                const float from = a[c] + (b[c] - a[c]) * ay, to = a[c + 1] + (b[c + 1] - a[c + 1]) * ay, step = (to - from) / CELL;
                for (int i = x; i < end; i++) o[i] = from + step * (float)(left + i + CELL / 2 - c * CELL);
                x = end;
            }
        }

        /** Whether any of [n] pixels from [left] on lies in the sky. */
        bool touches(int y, int left, int n) const {
            const float *a = &smooth[(size_t)((y + 4) / 8) * narrow], *b = a + narrow;
            for (int c = (left + 4) / 8; c <= (left + n - 1 + 4) / 8 + 1; c++) if (a[c] > 0 || b[c] > 0) return true;
            return false;
        }

        float darker(float shown, float black, float asked) const { return clamp(shown - std::log2(0.0146f * std::exp2(asked) + black), 0, 1.3f) * smoothly(0.03f, 0.1f, share); }
        static float concerns(float s, float level) { return 1 - smoothly(level + 0.7f, level + 2.7f, s); }
    };
    std::unique_ptr<Sky> sky;

    int first;  // the color that reaches the sensor's limit first, usually green
    int firstPlanes[2], otherPlanes[3], others;

    void findFirst() {
        first = min(wb[1], wb[2]) <= min(wb[0], wb[3]) ? 1 : wb[0] <= wb[3] ? 0 : 2;
        firstPlanes[0] = first == 1 ? 1 : first == 0 ? 0 : 3;
        firstPlanes[1] = first == 1 ? 2 : firstPlanes[0];
        others = 0;
        for (int p = 0; p < 4; p++) if (p != firstPlanes[0] && p != firstPlanes[1]) otherPlanes[others++] = p;
    }

    /** The lowest limit among some planes, from the shading of [n] pixels of all four planes. */
    void limitRow(const float* shade, int n, const int* planes, int count, float* __restrict o) const {
        for (int i = 0; i < count; i++) {
            const float *s = shade + (size_t)planes[i] * n, k = wb[planes[i]];
            if (i == 0) for (int x = 0; x < n; x++) o[x] = k * s[x];
            else for (int x = 0; x < n; x++) o[x] = min(o[x], k * s[x]);
        }
    }

    /** The brightest value the other two colors can still show, for one row of lens shading. */
    void fullRow(const float* shade, int n, float* o) const { limitRow(shade, n, otherPlanes, others, o); }

    /** Rebuilds the color that is full first from the two that still see a difference. */
    template <int FIRST>
    static void rebuildRow(int w, const float* __restrict limit, float* __restrict L, float* __restrict R, float* __restrict B) {
        for (int x = 0; x < w; x++) {
            float g = L[x] - (R[x] + B[x]) / 4, r = R[x] + g, b = B[x] + g;
            float own = FIRST == 0 ? r : FIRST == 1 ? g : b, rest = (r + g + b - own) / 2;
            float add = max(0.f, rest - own) * smoothStep(0.9f, 1, own / limit[x]);
            L[x] += add * (FIRST == 1 ? 0.5f : 0.25f);
            R[x] += FIRST == 0 ? add : FIRST == 1 ? -add : 0;
            B[x] += FIRST == 2 ? add : FIRST == 1 ? -add : 0;
        }
    }

    Floats tone;
    std::vector<uint16_t> ready;  // [tone] as finished levels
    // see displayColor in Develop.kt, in 64ths of a level. Small numbers, as every core reads them all over the place
    std::vector<uint16_t> rolled, own, plain;
    int rolledBits = 16;

    /** Where [n] pixels of a row, starting at [left] and [every] apart, lie between the points of the lens shading map. */
    struct Ramp {
        const int n;
        std::vector<int> ends, points;
        Work part;
        Ramp(const Develop& d, int left, int n, int every) : n(n), part(n) {
            const float step = (d.mapColumns - 1) / (d.w - 1.f);
            for (int i = 0; i < n; i++) {
                const float u = (float)(left + i * every) * step;
                const int c = min((int)u, max(d.mapColumns - 2, 0));
                part[i] = u - c;
                if (points.empty() || points.back() != c) {
                    if (i) ends.push_back(i);
                    points.push_back(c);
                }
            }
            ends.push_back(n);
        }
    };

    /** Lens shading of one plane for a part of row [y]. */
    void shadePlane(int y, int p, const Ramp& ramp, float* __restrict o) const {
        if (!map) {
            std::fill(o, o + ramp.n, 1.f);
            return;
        }
        const float v = y / (h - 1.f) * (mapRows - 1);
        const int y0 = min((int)v, max(mapRows - 2, 0)), y1 = min(y0 + 1, mapRows - 1);
        const float ay = v - y0;
        auto value = [&](int i) {
            i = min(i, mapColumns - 1);
            float t = map[(y0 * mapColumns + i) * 4 + p], u = map[(y1 * mapColumns + i) * 4 + p];
            return t + (u - t) * ay;
        };
        const float* part = ramp.part.data();
        for (int k = 0, i = 0; k < (int)ramp.ends.size(); k++) {
            const float a = value(ramp.points[k]), slope = value(ramp.points[k] + 1) - a;
            for (const int end = ramp.ends[k]; i < end; i++) o[i] = a + slope * part[i];
        }
    }

    /** All four planes, one after another. */
    void shadeRow(int y, const Ramp& ramp, float* o) const {
        for (int p = 0; p < 4; p++) shadePlane(y, p, ramp, o + (size_t)p * ramp.n);
    }

    void run() {
        watch.start();
        noiseGain = (wb[0] + wb[1] + wb[2] + wb[3]) / 4;
        findFirst();
        float peak = 0;
        for (int i = 0; i < (map ? mapColumns * mapRows : 1); i++) {
            float low = 1e9f;
            for (int k = 0; k < others; k++) low = min(low, wb[otherPlanes[k]] * (map ? map[i * 4 + otherPlanes[k]] : 1));
            peak = max(peak, low);
        }
        peak *= gain;
        white = peak;
        ToneGrid grid(w, h, max(16, max(w, h) / 48));
        if (localTone > 0) {
            // measured in rows by all cores, counted by one
            const int rows = (h + 2) / 4, columns = (w + 2) / 4;
            Work levels((size_t)rows * columns);
            const bool lit = face[2] > face[0] && spotX < 0 && !fixed;
            const bool night = measured > 150 && !fixed, colors = !fixed;
            // the room is judged by this, the view through a window is made from [levels]
            Work judged(counted < 1 ? levels.size() : 0);
            Work redder(colors ? levels.size() : 0), bluer(colors ? levels.size() : 0), veils(lit ? levels.size() : 0), whole;
            parallel(rows, 16, [&](int from, int until) {
                const Ramp ramp(*this, 0, columns, 4);
                Work shade((size_t)4 * columns), full(columns);
                for (int row = from; row < until; row++) {
                    const int y = 4 * row;
                    shadeRow(y, ramp, shade.data());
                    fullRow(shade.data(), columns, full.data());
                    float* o = &levels[(size_t)row * columns];
                    for (int c = 0; c < columns; c++) {
                        const int x = 4 * c;
                        float v[4];
                        for (int k = 0; k < 4; k++) {
                            int p = plane[k];
                            v[p] = min(full[c], image[(size_t)(y + k / 2) * w + x + k % 2] * wb[p] * shade[(size_t)p * columns + c]) * gain;
                        }
                        o[c] = (v[0] + v[1] + v[2] + v[3]) * 0.25f;
                        if (!judged.empty()) judged[(size_t)row * columns + c] = min(o[c], full[c] * gain * counted);
                        if (!colors) continue;
                        redder[(size_t)row * columns + c] = v[0] - (v[1] + v[2]) / 2;
                        bluer[(size_t)row * columns + c] = v[3] - (v[1] + v[2]) / 2;
                    }
                }
            });
            if (night) whole = levels;
            if (!fixed) findHaze(judged.empty() ? levels : judged, redder, bluer, rows, columns, grid.cell);
            if (night) {
                const Ramp ramp(*this, Sky::centre(0), max(1, columns / Sky::EACH), Sky::CELL);
                Work green(ramp.n);
                int greens = -1;
                sky.reset(new Sky(whole, redder, bluer, columns, rows, measured, rotation, [&](int x, int y, float v) {
                    if (greens != y) shadePlane(min(greens = y, h - 1), 1, ramp, green.data());
                    const float k = noiseGain * gain * green[x / Sky::CELL];
                    return (noiseS * v * k + noiseO * k * k) / frames / (Sky::CELL * Sky::CELL / 4);
                }, [&](int x, int y) {
                    float v;
                    hazeRow(haze, y, x, 1, 1, &v);
                    return v;
                }));
                if (sky->share == 0) sky.reset();
                else for (int y = 0; y < sky->rows; y++) for (int x = 0; x < sky->columns; x++) grid.mark(Sky::centre(x), Sky::centre(y), sky->found[(size_t)y * sky->columns + x], sky->much[(size_t)y * sky->columns + x], sky->clear[(size_t)y * sky->columns + x]);
            }
            parallel(rows, 16, [&](int from, int until) {
                float* __restrict o = levels.data();
                Work veil(columns, 0.f);
                for (int row = from; row < until; row++) {
                    float* __restrict p = o + (size_t)row * columns;
                    if (!haze.empty()) hazeRow(haze, 4 * row, 0, columns, 4, veil.data());
                    for (int c = 0; c < columns; c++) p[c] = stops(p[c] - veil[c]);
                    if (!judged.empty()) for (int c = 0; c < columns; c++) judged[(size_t)row * columns + c] = stops(judged[(size_t)row * columns + c] - veil[c]);
                    if (lit) std::copy(veil.begin(), veil.end(), veils.begin() + (size_t)row * columns);
                }
            });
            // whose light the face shows, as Person in Develop.kt
            float person = 0, hazy = 0;
            if (lit) {
                double light = 0, sum = 0, r = 0, b = 0, veil = 0;
                int n = 0;
                for (int row = 0; row < rows; row++) for (int c = 0; c < columns; c++) {
                    if (4 * c < face[0] * w || 4 * c >= face[2] * w || 4 * row < face[1] * h || 4 * row >= face[3] * h) continue;
                    const size_t i = (size_t)row * columns + c;
                    light += levels[i];
                    sum += std::exp2(levels[i]);
                    r += redder[i];
                    b += bluer[i];
                    veil += veils[i];
                    n++;
                }
                person = (float)(light / max(n, 1));
                hazy = (float)(veil / std::max(veil + n * std::exp2((double)person), 1e-9));
                const float red = (float)(r / std::max(sum, 1e-9)), blue = (float)(b / std::max(sum, 1e-9)), size = red * red + blue * blue, sure = clamp((std::sqrt(size) - 0.1f) * 10, 0, 1);
                skinWarmth = red - blue;
                skinRed = red;
                skinBlue = blue;
                const float middleX = (face[0] + face[2]) / 2 * w, middleY = (face[1] + face[3]) / 2 * h, wide = 1 / max(1.f, (face[2] - face[0]) * w), high = 1 / max(1.f, (face[3] - face[1]) * h);
                grid.skin.resize(grid.sum.size());
                parallel(rows, 16, [&](int from, int until) {
                    for (int row = from; row < until; row++) {
                        const size_t line = (size_t)row * columns;
                        const float *s = &levels[line], *u = &redder[line], *v = &bluer[line], dy = (4 * row - middleY) * high;
                        float* __restrict o = &veils[line];
                        for (int c = 0; c < columns; c++) {
                            const float dx = (4 * c - middleX) * wide, away = std::sqrt(dx * dx + dy * dy);
                            const float place = (1 - smoothStep(0.6f, 0.9f, away)) * (1 - smoothStep(1.5f, 2.5f, std::fabs(s[c] - person)));
                            const float scale = 1 / max(size * fastExp2(s[c]), 1e-9f), along = (u[c] * red + v[c] * blue) * scale, beside = std::fabs(u[c] * blue - v[c] * red) * scale;
                            const float color = sure * smoothStep(0.4f, 0.8f, along) * (1 - smoothStep(2, 3, along)) * (1 - smoothStep(0.5f, 1, beside));
                            const float veiled = o[c] / (o[c] + fastExp2(s[c]));
                            const float other = (sure - color) * smoothStep(0.45f, 0.6f, away) * (1 - smoothStep(0.2f, 0.5f, veiled));
                            o[c] = max(place * (1 - other), color) * smoothStep(person - 3.5f, person - 2, s[c]);
                        }
                    }
                });
            }
            int dark[68] = {}, tops[68] = {}, all = rows * columns;
            for (int row = 0; row < rows; row++) for (int c = 0; c < columns; c++) {
                const float s = levels[(size_t)row * columns + c];
                const size_t node = grid.add(4 * c, 4 * row, s);
                if (lit) grid.skin[node] += veils[(size_t)row * columns + c];
                tops[min(max((int)((s + 12) * 4), 0), 67)]++;
                dark[min(max((int)(((judged.empty() ? s : judged[(size_t)row * columns + c]) + 12) * 4), 0), 67)]++;
            }
            auto level = [&](float share, const int* of) {
                int left = (int)(all * share), bin = 0;
                while (bin < 67 && left >= of[bin]) left -= of[bin++];
                return bin / 4.f - 12;
            };
            const float bright = level(0.95f, dark);
            squeeze = min(0.8f, 2 * localTone * clamp(1 - (BRIGHT - MIDDLE) / max(bright - MIDDLE, 1e-3f), 0.15f, 0.55f));
            // as Exposure in Develop.kt
            auto average = [&](auto of) {
                double sum = 0;
                for (int i = 0; i < 68; i++) sum += (double)of(clamp((i + 0.5f) / 4 - 12 - asked, -8, 0)) * dark[i];
                return (float)(sum / max(all, 1));
            };
            const float seen = average([](float v) { return v; });
            shade = clamp(MIDDLE - seen + 1.5f, 2.4f, 4.5f);
            int beyond = 0;
            for (int i = 51; i < 68; i++) beyond += dark[i];
            const float lamps = spotX < 0 ? clamp(std::log2((float)beyond / max(all, 1) + 1e-6f) / 4.9f + 2.5f, 0, 1) : 0;
            // the light of what was tapped
            double tapped = 0;
            int count = 0;
            if (spotX >= 0) for (int row = 0; row < rows; row++) for (int c = 0; c < columns; c++) {
                if (std::fabs(4 * c - spotX * w) > 0.05f * w || std::fabs(4 * row - spotY * h) > 0.05f * w) continue;
                tapped += levels[(size_t)row * columns + c];
                count++;
            }
            const float spot = count ? (float)(tapped / count) : 0;
            float dim = 0, moved = 0, more = 0;
            auto usual = [&](float s) { return pulled(s) + moved; };
            auto change = [&](float s) { return usual(s) - 0.2f * dim * max(0.f, MIDDLE - 1 - s); };
            auto choose = [&](float lamps) {
                // as indoors() in Develop.kt
                const float indoors = 0.5f * automatic * smoothStep(-2, -1.3f, this->dim) * (1 - smoothStep(-1.1f, -0.3f, this->dim));
                dim = fixed ? 0 : clamp(this->dim + lamps * clamp(-3.2f - seen, 0, 1.3f), 0, 1);
                // as lit in Develop.kt
                const float t = lit ? clamp((person - asked - seen - 0.5f) / 1.5f, 0, 1) : 0, window = t * t * (3 - 2 * t);
                auto liftBy = [&](float tone) { return fixed ? 0 : (1 - 0.7f * dim) * min(0.6f, tone * (0.45f + 1.3f * automatic * clamp((-2.4f - seen) / 1.5f, 0, 1))) * (1 - 0.65f * window); };
                lift = liftBy(min(localTone, 0.35f));
                extra = liftBy(localTone) - lift;
                const float aim = seen + automatic * (-1.9f + (seen + 2.3f) / 3 - seen) + asked - 1.6f * dim;
                const float wish = aim - average([&](float v) { return v + asked + pulled(v + asked); });
                // as lightestOf() in Develop.kt: a window is white anyway and must not turn the whole room dark
                float lightest = bright;
                if (beyond < all) {
                    // as surelyWindow() in Develop.kt
                    double far = 0;
                    for (int i = 0; i < 68; i++) far += (double)((float)dark[i] * smoothStep(1.25f, 1.75f, i / 4.f - 12));
                    const float sure = smoothStep(0.015f, 0.03f, (float)(far / max(all, 1)));
                    // as lightestPart() in Develop.kt
                    auto part = [&](bool room) {
                        float counts[68];
                        double wanted = 0, got = 0, sum = 0;
                        for (int i = 0; i < 68; i++) wanted += counts[i] = room && i >= 51 ? 0.f : (float)dark[i];
                        wanted *= 0.15f;
                        for (int i = 67; i >= 0; i--) {
                            const double more = std::min((double)counts[i], wanted - got);
                            sum += more * (i / 4.f - 12);
                            got += more;
                        }
                        return got > 0 ? (float)(sum / got) : -12.f;
                    };
                    const float whole = part(false), room = part(true), without = room + (max(whole, room) - room) * smoothStep(0.2f, 0.9f, (float)beyond / all);
                    lightest += (without + (whole - without) * hazeLamp * (1 - sure) - bright) * smoothStep(-2, -1.3f, this->dim) * (1 - smoothStep(-0.6f, 0, this->dim));
                }
                const float now = std::exp2(lightest - asked) * fastExp2(pulled(lightest));
                auto boostBy = [&](float wish) {
                    if (fixed) return 1.f;
                    const float scene = max(min(std::exp2(clamp(wish, -0.75f - dim, count ? 3.f : 1.15f)), max(1.f, 1.7f / now)), min((0.41f - 0.05f * dim) / now, 1.5f));
                    if (!count) return scene;
                    const float shown = spot - asked + pulled(spot) + std::log2(scene);
                    return scene * std::exp2(clamp(clamp(shown, -2.8f, -0.9f) - shown, -0.7f, 0.35f));   // as LITTLE in Develop.kt
                };
                boost = boostBy(wish - indoors);
                // as WALL in Develop.kt: a large white wall in a room with its lamps on must not glare
                if (!fixed && !count) {
                    int left = 0, bin = 0;
                    for (int i = 0; i < 51; i++) left += dark[i];
                    left = (int)((int64_t)left * 3 / 4);
                    while (bin < 50 && left >= dark[bin]) left -= dark[bin++];
                    const float pale = (bin + (float)left / (float)max(1, dark[bin])) / 4 - 12, shown = pale - asked + pulled(pale) + std::log2(boost);
                    boost *= std::exp2(clamp(std::log2(0.31f) - shown, -0.4f, 0) * smoothStep(-1.3f, -0.9f, this->dim) * lamps * (1 - dim));
                }
                const float kept = std::log2(boostBy(wish) / boost);
                // only skin changes for the sake of a face, see Exposure in Develop.kt
                moved = std::log2(boost);
                const float shown = person - asked + kept + usual(person), least = -2.4f + 0.1f * dim;
                auto wanted = [&](float most) { return lit ? clamp(clamp(shown, least, max(least, most - 0.4f * dim)) - shown, -0.9f - window, 1.2f - 0.6f * hazy + 1.4f * dim) + kept : 0; };
                // what Night adds is for the room
                const float down = min(0.f, wanted(-1.7f)) * window;
                more = wanted(-1.7f - max(0.f, forShade)) - down;
                moved += down;
                boost *= std::exp2(down);
            };
            // whoever is in the picture is shown as without the lamps, see alone in Develop.kt
            choose(lit ? 0 : lamps);
            const float aloneLift = lift, aloneExtra = extra, aloneMoved = moved, aloneDim = dim, aloneMore = more;
            if (lit && lamps > 0) choose(lamps);
            // by how many stops skin changes
            auto skinned = [&](float s) {
                const float beyond = clamp(aloneMore > 0 ? s - person : person - s, 0, 2);
                return pulled(s, aloneLift, aloneExtra) + aloneMoved - 0.2f * aloneDim * max(0.f, MIDDLE - 1 - s) + aloneMore * (1 - 0.25f * beyond);
            };
            float s = level(0.005f, dark);
            blackPoint = min(0.025f, fastExp2(s + change(s)));
            // room for the brightest light that is really there, see Develop.kt
            float top = min(peak, fastExp2(level(0.998f, tops) + 1));
            white = top * fastExp2(change(stops(top)));
            grid.smooth();
            if (lit && warm > 1 && !haze.empty()) {
                // as Cooler in Develop.kt
                const float sure = smoothStep(0.3f, 0.5f, skinWarmth);
                coolRed = 0.75f * (1 - 1 / warm);
                coolBlue = 0.75f * (warm - 1);
                skinNear.resize(grid.sum.size() / ToneGrid::BINS);
                for (size_t node = 0; node < skinNear.size(); node++) {
                    float own = 0, every = 1e-4f;
                    for (size_t i = node * ToneGrid::BINS; i < (node + 1) * ToneGrid::BINS; i++) {
                        own += grid.skin[i];
                        every += grid.count[i];
                    }
                    skinNear[node] = min(1.f, 3 * own / every) * sure;
                }
            }
            // whoever taps the sky wants to see it
            const float below = sky && count ? Sky::smoothly(sky->level + 0.5f, sky->level + 1.5f, spot) : 1;
            grid.decide([&](size_t node, float light, float s, float skin, float above, float level) {
                const float all = change(s);
                return all + (skin > 0 ? (skinned(s) - all) * skin : 0) - (glare == 0 ? 0 : glareAt(node, light) * grid.besideLamp(s) * max(0.f, 1 - skin)) - (above == 0 ? 0 : sky->darker(level + change(level), blackPoint, asked) * below * above * Sky::concerns(s, level) * max(0.f, 1 - skin));
            }, this->usual);
        }
        white = max(1.f, white);
        const float bend = bendFor(white);
        if (bend != 0) {
            // as crispFor() in Develop.kt
            const float a = 1 + bend * (white - KNEE), slope = white * (1 - KNEE) * bend / (a * std::log(a));
            crisp = clamp(0.6f * (1 / slope - 1), 0, 1.5f);
        }
        whiteStops = std::log2(white);
        tone.resize(TONES);
        for (auto* t : {&ready, &rolled, &own, &plain}) t->resize(TONES);
        // the largest of [rolled] is the square root of [white], which has to fit as well
        rolledBits = 16;
        while (std::sqrt(white) * (1 << rolledBits) > 65535) rolledBits--;
        for (int i = 0; i < TONES; i++) {
            float q = i / (TONES - 1.f), v = q * q * white;
            tone[i] = displayTone(v, white, contrast, bend);
            ready[i] = (uint16_t)(tone[i] * 1023 + 0.5f);
            own[i] = (uint16_t)((tone[i] * (1 - KEEP) * 1023 + 0.5f) * 64);
            plain[i] = (uint16_t)(displayTone(q * q, 1, contrast, 0) * KEEP * 1023 * 64 + 0.5f);
            // how far a color moves along the square-root scale of [plain] when its brightest part is at i
            rolled[i] = bend == 0 || v <= KNEE ? 0 : (uint16_t)((1 << rolledBits) * std::sqrt((KNEE + (1 - KNEE) * std::log(1 + bend * (v - KNEE)) / std::log(1 + bend * (white - KNEE))) / (q * q)));
        }
        watch.lap("measure");
        if (denoise > 0) findBlotches();
        if (denoise > 0 && sky) sky->leaveOut(cells->light, cells->columns, cells->rows, gain);
        watch.lap("blotches");
        const int down = max(1, (h + HEIGHT / 2) / HEIGHT), across = max(1, (w + WIDTH / 2) / WIDTH);
        parallel(down * across, 1, [&](int job, int) {
            // even edges, so that every part starts with the same color of the sensor's pattern
            auto edge = [](int size, int k, int parts) { return k == parts ? size : (int)((int64_t)size * k / parts) & ~1; };
            const int r = job / across, k = job % across;
            Tile(*this, edge(h, r, down), edge(h, r + 1, down), edge(w, k, across), edge(w, k + 1, across), localTone > 0 ? &grid : nullptr).run();
        });
        watch.lap("develop");
    }

    static constexpr int CELL = 4;  // blocks of 2x2 pixels along each side of a cell, and cells along each side of a larger one
    static constexpr float LESS = 0.5916f;  // color differences count for less than brightness: the square root of 0.35

    /** A small picture, as Level in Blotches.kt: brightness, red and blue against green, and how much of their differences is noise. */
    struct Level {
        const int columns, rows;
        Floats light, red, blue, alike, own;
        Level(int columns, int rows) : columns(columns), rows(rows) {
            for (Floats* a : {&light, &red, &blue, &alike, &own}) a->resize((size_t)columns * rows);
        }

        /** The color at [n] places of a finer picture, [CELL] to a cell, from place [x] in row [y] on. [t] has room for columns + 2, [o] for n + 8. */
        const float* between(const Floats& a, int x, int y, int n, float* t, float* __restrict o) const {
            const float fy = clamp((y - (CELL - 1) / 2.f) / CELL, 0, rows - 1.f);
            const int y0 = (int)fy, first = (x + 2) / CELL - 1, groups = (n + 2 * CELL - 2) / CELL;
            const float ay = fy - y0, *p = &a[(size_t)y0 * columns], *q = &a[(size_t)min(y0 + 1, rows - 1) * columns];
            for (int c = first; c <= first + groups; c++) {
                const int k = min(max(c, 0), columns - 1);
                t[c - first] = p[k] + (q[k] - p[k]) * ay;
            }
            static const float part[CELL] = {0.125f, 0.375f, 0.625f, 0.875f};
            for (int c = 0; c < groups; c++) for (int i = 0; i < CELL; i++) o[c * CELL + i] = t[c] + (t[c + 1] - t[c]) * part[i];
            return o + x - (first * CELL + 2);
        }
    };

    std::unique_ptr<Level> cells;

    /** Finds the colors of cells of 8x8 and of 32x32 pixels, for taking blotches out. As Blotches.kt. */
    void findBlotches() {
        const int hw = w / 2, hh = h / 2;
        cells.reset(new Level((hw + CELL - 1) / CELL, (hh + CELL - 1) / CELL));
        parallel(cells->rows, 4, [&](int from, int until) {
            const int n = cells->columns, whole = hw / CELL;
            const Ramp ramp(*this, CELL, n, 2 * CELL);
            Work shade((size_t)4 * n), full(n), most((size_t)16 * n), sums((size_t)16 * n), count(4 * n);
            for (int cy = from; cy < until; cy++) {
                shadeRow(2 * CELL * cy + CELL, ramp, shade.data());
                fullRow(shade.data(), n, full.data());
                for (int k = 0; k < 4; k++) {
                    const float *s = &shade[(size_t)plane[k] * n], own = wb[plane[k]];
                    float* o = &most[(size_t)(k / 2) * 4 * n + k % 2];
                    for (int c = 0; c < n; c++) o[4 * c] = o[4 * c + 2] = full[c] / (own * s[c]);
                }
                std::fill(sums.begin(), sums.begin() + 8 * n, 0.f);
                std::fill(count.begin(), count.end(), 0.f);
                const int top = cy * CELL, bottom = min(hh, top + CELL);
                for (int y = 2 * top; y < 2 * bottom; y++) {
                    const float *__restrict in = image + (size_t)y * w, *__restrict limit = &most[(size_t)(y & 1) * 4 * n];
                    float* __restrict o = &sums[(size_t)(y & 1) * 4 * n];
                    for (int c = 0; c < whole; c++) for (int i = 0; i < 4; i++) o[4 * c + i] += min(in[8 * c + i], limit[4 * c + i]) + min(in[8 * c + 4 + i], limit[4 * c + i]);
                    for (int x = 8 * whole; x < 2 * hw; x++) o[4 * whole + x % 4] += min(in[x], limit[4 * whole + x % 4]);
                }
                if (weights) for (int y = top; y < bottom; y++) {
                    const float* __restrict in = weights + (size_t)y * hw;
                    float* __restrict o = count.data();
                    for (int x = 0; x < hw; x++) o[x] += in[x];
                }
                const size_t line = (size_t)cy * n;
                for (int c = 0; c < n; c++) {
                    const int blocks = (min(hw, (c + 1) * CELL) - c * CELL) * (bottom - top);
                    const float each = 1.f / blocks, clean = 1 / (weights ? count[4 * c] + count[4 * c + 1] + count[4 * c + 2] + count[4 * c + 3] : frames * blocks);
                    float mean[4], noise[4];
                    for (int k = 0; k < 4; k++) {
                        const int p = plane[k];
                        const float *s = &sums[(size_t)(k / 2) * 4 * n + 4 * c + k % 2], own = wb[p] * shade[(size_t)p * n + c], v = (s[0] + s[2]) * each;
                        mean[p] = v * own;
                        noise[p] = (noiseS * max(v, 0.f) + noiseO) * own * own * clean;
                    }
                    const float green = (mean[1] + mean[2]) / 2, noiseGreen = (noise[1] + noise[2]) / 4, r = mean[0] - green, b = mean[3] - green;
                    const float colors = noise[0] + 2 * noiseGreen + noise[3];
                    cells->red[line + c] = r;
                    cells->blue[line + c] = b;
                    cells->light[line + c] = green + (r + b) / 4;
                    cells->alike[line + c] = 16 * denoise * ((noise[0] + 4 * noiseGreen + noise[3]) / 16 + LESS * LESS * colors);
                    cells->own[line + c] = 0.3f * denoise * colors;
                }
            }
        });
        Level large((cells->columns + CELL - 1) / CELL, (cells->rows + CELL - 1) / CELL);
        for (int y = 0; y < large.rows; y++) for (int x = 0; x < large.columns; x++) {
            const int right = min(cells->columns, (x + 1) * CELL), bottom = min(cells->rows, (y + 1) * CELL);
            const float each = 1.f / ((right - x * CELL) * (bottom - y * CELL));
            float l = 0, r = 0, b = 0, alike = 0;
            for (int j = y * CELL; j < bottom; j++) for (int i = x * CELL; i < right; i++) {
                const size_t k = (size_t)j * cells->columns + i;
                l += cells->light[k];
                r += cells->red[k];
                b += cells->blue[k];
                alike += cells->alike[k];
            }
            const size_t k = (size_t)y * large.columns + x;
            large.light[k] = l * each;
            large.red[k] = r * each;
            large.blue[k] = b * each;
            large.alike[k] = alike * each * each;
        }
        average(large, nullptr);
        average(*cells, &large);
    }

    /** Gives each cell the color of those around it that look the same, and then that of the [coarser] ones where it hardly differs. */
    static void average(Level& a, const Level* coarser) {
        const int n = a.columns, reach = 4;
        Floats red(a.red.size()), blue(a.red.size());
        parallel(a.rows, 12, [&](int from, int until) {
            const int top = max(0, from - reach), end = min(a.rows, until + reach);
            Averager like(n, end - top, 3, a.rows - 1, true);
            Work limit(n), r(n), b(n), line(n + 2), wide(n + 8), wide2(n + 8);
            for (int y = top; y < end; y++) {
                const size_t at = (size_t)y * n;
                for (int x = 0; x < n; x++) {
                    r[x] = a.red[at + x] * LESS;
                    b[x] = a.blue[at + x] * LESS;
                }
                like.fill(0, y, &a.light[at]);
                like.fill(1, y, r.data());
                like.fill(2, y, b.data());
            }
            float* to[] = {r.data(), b.data()};
            for (int y = from; y < until; y++) {
                const size_t at = (size_t)y * n;
                for (int x = 0; x < n; x++) limit[x] = 1 / (a.alike[at + x] + 1e-14f);
                like.color(y, limit.data(), to);
                for (int x = 0; x < n; x++) {
                    r[x] = a.red[at + x] + r[x] * (1 / LESS);
                    b[x] = a.blue[at + x] + b[x] * (1 / LESS);
                }
                if (coarser) settle(coarser->between(coarser->red, 0, y, n, line.data(), wide.data()), coarser->between(coarser->blue, 0, y, n, line.data(), wide2.data()), n, &a.own[at], r.data(), b.data());
                memcpy(&red[at], r.data(), n * sizeof(float));
                memcpy(&blue[at], b.data(), n * sizeof(float));
            }
        });
        a.red.swap(red);
        a.blue.swap(blue);
    }

    /** Moves colors to those of a coarser picture, the less the more they differ. [noise] is the variance of a color before it was averaged. */
    static void settle(const float* __restrict coarseR, const float* __restrict coarseB, int n, const float* __restrict noise, float* __restrict r, float* __restrict b) {
        for (int x = 0; x < n; x++) {
            const float dr = r[x] - coarseR[x], db = b[x] - coarseB[x], apart = dr * dr + db * db, stays = apart / (apart + noise[x] + 1e-14f);
            r[x] = coarseR[x] + dr * stays;
            b[x] = coarseB[x] + db * stays;
        }
    }

    /**
     * The rows of a plane that were made last. A new one takes the place of the oldest, so nothing ever moves, and as few are
     * kept as the next steps need: what fits in the cache does not have to be fetched from main memory again.
     */
    struct Rows {
        int w, count, end;  // the next row to make
        Work d;
        Rows(int w, int count, int first) : w(w), count(count), end(first), d((size_t)w * count) {}
        float* operator[](int y) { return d.data() + (size_t)(y % count) * w; }
    };

    /** One part of the picture, with enough beside it for every filter. */
    struct Tile {
        const Develop& d;
        const ToneGrid* grid;
        const int from, until, left, right;  // what it has to deliver
        const int x0, w, hw, pw, first;      // what it works on; a few mirrored pixels on every side keep filling colors simple
        const bool clean, texture;
        const Ramp ramp;
        Rows bayer, limits, greens, luma, red, blue, smooth, around, halfL, halfR, halfB, cleanR, cleanB, fulls, greenshade;
        Averager likeLuma, likeColor;
        Work shade, full, noise, expected, likely, limit, change, change2, faint, coarseR, coarseB, detail, lift, veil, beside, own, line, cr, cb, slice, sum, count, column, share;
        std::vector<uint16_t, Reuse<uint16_t>> index;
        int shared = 0;  // how many rows are in the sums of [surroundings], 0 before the first

        static constexpr int PAD = 4;

        Tile(const Develop& d, int from, int until, int left, int right, const ToneGrid* grid)
            : d(d), grid(grid), from(from), until(until), left(left), right(right), x0(max(0, left - SIDE)), w(min(d.w, right + SIDE) - x0), hw(w / 2), pw(w + 2 * PAD),
              first(max(0, from - MARGIN)), clean(d.denoise > 0), texture(grid && d.crisp > 0), ramp(d, x0, w, 1), bayer(pw, SLAB + 6, max(0, first - 3)), limits(w, SLAB + 3, bayer.end), greens(pw, SLAB + 2, max(0, first - 1)),
              luma(w, SLAB + MARGIN + 1, first), red(w, clean ? SLAB : SLAB + MARGIN, first), blue(w, red.count, first), smooth(w, clean ? SLAB + 3 : 0, max(0, from - 3)), around(w, texture ? SLAB + 2 * AROUND : 0, max(0, from - AROUND)),
              halfL(hw, clean ? SLAB / 2 + 7 : 0, first / 2), halfR(hw, halfL.count, first / 2), halfB(hw, halfL.count, first / 2),
              cleanR(hw, clean ? SLAB / 2 + 2 : 0, max(0, from / 2 - 1)), cleanB(hw, cleanR.count, cleanR.end),
              fulls(w, MARGIN + SLAB + 4, first), greenshade(w, fulls.count, first),
              likeLuma(w, clean ? SLAB + 6 : 0, 2, d.h - 1), likeColor(hw, clean ? SLAB / 2 + 9 : 0, 3, d.h / 2 - 1),
              shade((size_t)4 * w), full(w), noise(w), expected(w), likely(w + 4), limit(w), change(w), change2(w), faint(hw), coarseR(w + 8), coarseB(w + 8), detail(w, 0.f), lift(w, d.gain), veil(w, 0.f), beside(w, 0.f), own(w), line(w), cr(w), cb(w), sum(w), count(w),
              column((size_t)2 * (w + 2 * AROUND + 4)), share(w), index((size_t)3 * w) {}

        void run() {
            // the first rows need some above them, which are made a few at a time as well
            for (int row = max(0, from - MARGIN); row < until; row += SLAB) slab(row, min(row + SLAB, until));
        }

        /** Every step makes just the rows that the next steps need for the rows up to [until]. */
        void slab(int row, int until) {
            const int bottom = min(d.h, until + MARGIN);
            while (luma.end < bottom) {
                const int next = min(bottom, luma.end + SLAB);
                readBayer(min(d.h, next + 3));
                while (greens.end < min(d.h, next + 1)) greenRow(greens.end);
                while (luma.end < next) fillRow(luma.end);
                if (clean) shrinkRows(next / 2);
            }
            if (clean) {
                smoothRows(min(d.h, until + 3));
                cleanColor(min(d.h / 2, until / 2 + 1));
            }
            if (texture) surroundings(min(d.h, until + AROUND));
            for (int y = max(row, from); y < until; y++) deliver(y);
        }

        // noise[] holds k/frames; the variance of a signal s is (S*s + O*k) * k/frames
        float variance(float signal, float perFrame, float k) const { return (d.noiseS * max(signal, 0.f) + d.noiseO * k) * perFrame; }

        /** How much noise the lens correction and the number of frames leave in a row; [green] is the shading of the green pixels. */
        void noiseRow(int y, const float* __restrict green, float* __restrict o) const {
            if (!d.weights) {
                const float k = d.noiseGain / d.frames;
                for (int x = 0; x < w; x++) o[x] = green[x] * k;
                return;
            }
            const float *k = d.weights + (size_t)min(y / 2, d.h / 2 - 1) * (d.w / 2) + x0 / 2, gain = d.noiseGain;
            const int pairs = min(w, d.w / 2 * 2 - x0) / 2;
            for (int i = 0; i < pairs; i++) {
                const float each = gain / k[i];
                o[2 * i] = green[2 * i] * each;
                o[2 * i + 1] = green[2 * i + 1] * each;
            }
            for (int x = 2 * pairs; x < w; x++) o[x] = green[x] * gain / k[pairs - 1];
        }

        /** Light corrected for the lens and the white balance, and nowhere brighter than all colors can show. */
        void readBayer(int end) {
            for (int y = bayer.end; y < end; y++) {
                d.shadeRow(y, ramp, shade.data());
                d.fullRow(shade.data(), w, full.data());
                memcpy(fulls[y], full.data(), (size_t)w * sizeof(float));
                memcpy(greenshade[y], &shade[w], (size_t)w * sizeof(float));
                d.limitRow(shade.data(), w, d.firstPlanes, d.first == 1 ? 2 : 1, limits[y]);
                const float *__restrict in = d.image + (size_t)y * d.w + x0, *fu = full.data();
                float* __restrict o = bayer[y] + PAD;
                const int p0 = d.plane[(y & 1) * 2], p1 = d.plane[(y & 1) * 2 + 1];
                const float *s0 = &shade[(size_t)p0 * w], *s1 = &shade[(size_t)p1 * w], k0 = d.wb[p0], k1 = d.wb[p1];
                for (int x = 0; x + 1 < w; x += 2) {
                    o[x] = min(fu[x], in[x] * k0 * s0[x]);
                    o[x + 1] = min(fu[x + 1], in[x + 1] * k1 * s1[x + 1]);
                }
                if (w & 1) o[w - 1] = min(fu[w - 1], in[w - 1] * k0 * s0[w - 1]);
                for (int k = 1; k < PAD; k++) {
                    o[-k] = o[k];
                    o[w - 1 + k] = o[w - 1 - k];
                }
            }
            bayer.end = limits.end = fulls.end = greenshade.end = max(bayer.end, end);
        }

        int mirrored(int y) const { return y < 0 ? -y : y >= d.h ? 2 * d.h - 2 - y : y; }

        /** Green everywhere, along edges instead of across them, as greenAt() in Demosaic.kt. */
        void greenRow(int y) {
            auto line = [&](int y) { return bayer[mirrored(y)] + PAD; };
            const float *up2 = line(y - 2), *up = line(y - 1), *here = line(y), *down = line(y + 1), *down2 = line(y + 2);
            float* __restrict o = greens[y] + PAD;
            // the green pixels are there already. The first and last column beyond the border are needed too
            memcpy(o - 1, here - 1, (w + 2) * sizeof(float));
            const int other = d.cfa[(y & 1) * 2] == 1 ? 1 : 0;
            for (int x = other == 1 ? -1 : 0; x <= w; x += 2) {
                const float c = here[x], a = here[x - 1], b = here[x + 1], e = up[x], f = down[x];
                const float bendAcross = 2 * c - here[x - 2] - here[x + 2], bendAlong = 2 * c - up2[x] - down2[x];
                const float across = within((a + b) * 0.5f + bendAcross * 0.25f, a, b), along = within((e + f) * 0.5f + bendAlong * 0.25f, e, f);
                const float changeAcross = std::fabs(a - b) + std::fabs(bendAcross) + 1e-6f, changeAlong = std::fabs(e - f) + std::fabs(bendAlong) + 1e-6f;
                o[x] = (across * changeAlong + along * changeAcross) / (changeAcross + changeAlong);
            }
            greens.end = y + 1;
        }

        static inline float within(float v, float a, float b) {
            const float low = min(a, b), high = max(a, b);
            return min(max(v, low - 0.2f * std::fabs(low)), high + 0.25f * std::fabs(high));
        }

        /** How a color differs from green between two pixels, the one that is as bright as [g] counting most. */
        static inline float between(float c1, float g1, float c2, float g2, float g, float least) {
            const float apart1 = std::fabs(g1 - g) + least, apart2 = std::fabs(g2 - g) + least;
            return ((c1 - g1) * apart2 + (c2 - g2) * apart1) / (apart1 + apart2);
        }

        /** Fills in the two colors each pixel did not see, as demosaicPixel() in Demosaic.kt, and splits brightness from color. */
        void fillRow(int y) {
            const int above = mirrored(y - 1), below = mirrored(y + 1);
            const float *up = bayer[above] + PAD, *here = bayer[y] + PAD, *down = bayer[below] + PAD;
            const float *gu = greens[above] + PAD, *gh = greens[y] + PAD, *gd = greens[below] + PAD;
            float *__restrict L = luma[y], *__restrict R = red[y], *__restrict B = blue[y];
            for (int phase = 0; phase < 2; phase++) {
                const int own = d.cfa[(y & 1) * 2 + phase], side = d.cfa[(y & 1) * 2 + (phase ^ 1)];
                if (own == 1) {
                    float *__restrict across = side == 0 ? R : B, *__restrict along = side == 0 ? B : R;
                    for (int x = phase; x < w; x += 2) {
                        const float g = here[x], least = 0.05f * std::fabs(g) + 1e-3f;
                        const float a = between(here[x - 1], gh[x - 1], here[x + 1], gh[x + 1], g, least), b = between(up[x], gu[x], down[x], gd[x], g, least);
                        across[x] = a;
                        along[x] = b;
                        L[x] = g + (a + b) * 0.25f;
                    }
                } else {
                    float *__restrict seen = own == 0 ? R : B, *__restrict missing = own == 0 ? B : R;
                    for (int x = phase; x < w; x += 2) {
                        const float g = gh[x], least = 0.05f * std::fabs(g) + 1e-3f, a = here[x] - g;
                        const float b = (between(up[x - 1], gu[x - 1], down[x + 1], gd[x + 1], g, least) + between(up[x + 1], gu[x + 1], down[x - 1], gd[x - 1], g, least)) * 0.5f;
                        seen[x] = a;
                        missing[x] = b;
                        L[x] = g + (a + b) * 0.25f;
                    }
                }
            }
            auto rebuild = d.first == 0 ? rebuildRow<0> : d.first == 1 ? rebuildRow<1> : rebuildRow<2>;
            rebuild(w, limits[y], L, R, B);
            luma.end = red.end = blue.end = y + 1;
        }

        /** Averages of 3x3 pixels, which decide what looks alike. */
        void smoothRows(int end) {
            float* s = line.data();
            for (int y = smooth.end; y < end; y++) {
                const bool edge = y == 0 || y == d.h - 1;
                const float *p = luma[max(0, y - 1)], *q = luma[y], *r = luma[min(d.h - 1, y + 1)], rows = edge ? 2 : 3, third = 1 / (3 * rows);
                if (!edge) for (int x = 0; x < w; x++) s[x] = p[x] + q[x] + r[x];
                else for (int x = 0; x < w; x++) s[x] = p[x] + r[x];
                float* o = smooth[y];
                for (int x = 1; x < w - 1; x++) o[x] = (s[x - 1] + s[x] + s[x + 1]) * third;
                o[0] = (s[0] + s[1]) / (2 * rows);
                o[w - 1] = (s[w - 1] + s[w - 2]) / (2 * rows);
                likeLuma.fill(0, y, o);
                likeLuma.fill(1, y, q);
            }
            smooth.end = max(smooth.end, end);
        }

        /** Colors at half size, where averaging them reaches further for less work. */
        void shrinkRows(int end) {
            const float scales[] = {0.25f, 0.25f * LESS, 0.25f * LESS};
            Rows *in[] = {&luma, &red, &blue}, *out[] = {&halfL, &halfR, &halfB};
            for (int y = halfL.end; y < end; y++) for (int k = 0; k < 3; k++) {
                const float *p = (*in[k])[2 * y], *q = (*in[k])[2 * y + 1], scale = scales[k];
                float* __restrict t = (*out[k])[y];
                for (int x = 0; x < hw; x++) t[x] = (p[2 * x] + p[2 * x + 1] + q[2 * x] + q[2 * x + 1]) * scale;
                likeColor.fill(k, y, t);
            }
            for (Rows* r : out) r->end = max(r->end, end);
        }

        void cleanColor(int end) {
            for (int y = cleanR.end; y < end; y++) {
                const float *l = halfL[y], *r = halfR[y], *b = halfB[y], *green = greenshade[min(2 * y, d.h - 1)], denoise = d.denoise, gain = d.noiseGain;
                float *few = limit.data(), *to[] = {change.data(), change2.data()};
                noiseRow(2 * y, green, noise.data());
                float* __restrict faint = this->faint.data();
                for (int x = 0; x < hw; x++) faint[x] = denoise * variance(l[x], noise[2 * x], gain * green[2 * x]);
                for (int x = 0; x < hw; x++) few[x] = 1 / (12 * faint[x] + 1e-12f);
                likeColor.color(y, few, to);
                float *__restrict cr = cleanR[y], *__restrict cb = cleanB[y];
                for (int x = 0; x < hw; x++) {
                    cr[x] = (r[x] + to[0][x]) * (1 / LESS);
                    cb[x] = (b[x] + to[1][x]) * (1 / LESS);
                    faint[x] *= 1.4f;
                }
                settle(d.cells->between(d.cells->red, x0 / 2, y, hw, line.data(), coarseR.data()), d.cells->between(d.cells->blue, x0 / 2, y, hw, line.data(), coarseB.data()), hw, faint, cr, cb);
                borrow(y, green, cr, cb);
            }
            cleanR.end = cleanB.end = max(cleanR.end, end);
        }

        /** As borrow() in Develop.kt: at an edge beside something nearly white, color comes from all the light around. */
        void borrow(int y, const float* green, float* __restrict cr, float* __restrict cb) {
            const float *l[5], *r[5], *b[5];
            for (int k = 0; k < 5; k++) {
                const int j = clamp(y + k - 2, 0, d.h / 2 - 1);
                l[k] = halfL[j];
                r[k] = halfR[j];
                b[k] = halfB[j];
            }
            // first five above each other, with two places more on both sides
            float *top = full.data() + 2, *low = expected.data() + 2, *all = likely.data() + 2, *allR = change.data() + 2, *allB = change2.data() + 2;
            for (int x = 0; x < hw; x++) {
                top[x] = max(max(l[1][x], l[2][x]), l[3][x]);
                low[x] = min(min(l[1][x], l[2][x]), l[3][x]);
                all[x] = l[0][x] + l[1][x] + l[2][x] + l[3][x] + l[4][x];
                allR[x] = r[0][x] + r[1][x] + r[2][x] + r[3][x] + r[4][x];
                allB[x] = b[0][x] + b[1][x] + b[2][x] + b[3][x] + b[4][x];
            }
            for (float* t : {top, low, all, allR, allB}) {
                t[-1] = t[-2] = t[0];
                t[hw] = t[hw + 1] = t[hw - 1];
            }
            const float light = d.gain, *own = l[2];
            for (int x = 0; x < hw; x++) {
                const float high = max(max(top[x - 1], top[x]), top[x + 1]), dark = min(min(low[x - 1], low[x]), low[x + 1]);
                const float c = clamp(((high - dark) / (high + dark + 1e-6f) - 0.3f) * (1 / 0.3f), 0, 1), w = clamp((high * light - 0.5f) * (1 / 0.7f), 0, 1);
                // what comes close to the sensor's limit has lost its color, green first
                const float f = clamp((high / (d.wb[1] * green[2 * x]) - 0.4f) * (1 / 0.4f), 0, 1), known = 1 - f * f * (3 - 2 * f);
                const float edge = c * c * (3 - 2 * c) * w * w * (3 - 2 * w), share = known * own[x] / ((all[x - 2] + all[x - 1] + all[x] + all[x + 1] + all[x + 2]) * LESS + 1e-6f);
                // which may take color away but never add any
                const float red = cr[x], blue = cb[x], mostR = std::fabs(red), mostB = std::fabs(blue);
                cr[x] = red + (clamp((allR[x - 2] + allR[x - 1] + allR[x] + allR[x + 1] + allR[x + 2]) * share, -mostR, mostR) - red) * edge;
                cb[x] = blue + (clamp((allB[x - 2] + allB[x - 1] + allB[x] + allB[x + 1] + allB[x + 2]) * share, -mostB, mostB) - blue) * edge;
            }
        }

        /** Colors back at full size: every pixel lies a quarter of the way from its own block to the next. */
        void widen(Rows& from, int y, float* __restrict o) {
            const float fy = clamp((y - 0.5f) / 2, 0, d.h / 2 - 1.f);
            const int a = (int)fy;
            const float ay = fy - a, *p = from[a], *q = from[min(a + 1, d.h / 2 - 1)];
            float* t = line.data() + 1;  // hw + 2 numbers fit, as w is at least 4
            for (int x = 0; x < hw; x++) t[x] = p[x] + (q[x] - p[x]) * ay;
            t[-1] = t[0];
            t[hw] = t[hw - 1];
            for (int x = 0; x < hw; x++) {
                o[2 * x] = 0.75f * t[x] + 0.25f * t[x - 1];
                o[2 * x + 1] = 0.75f * t[x] + 0.25f * t[x + 1];
            }
            if (w & 1) o[w - 1] = t[hw - 1];
        }

        /** As surroundings() in Develop.kt. */
        void surroundings(int end) {
            const int n = w + 2 * AROUND;
            float *sums = column.data(), *four = sums + n + 4, *inner = sums + AROUND;
            for (int y = around.end; y < end; y++) {
                const int j0 = max(0, y - AROUND), j1 = min(d.h - 1, y + AROUND);
                // the sums move down with the rows and start afresh now and then, before rounding adds up
                if (shared == 0 || (y > from + AROUND && (y - from - AROUND) % 32 == 0)) {
                    std::fill(sums, sums + n + 4, 0.f);
                    for (int j = j0; j <= j1; j++) {
                        const float* p = luma[j];
                        for (int x = 0; x < w; x++) inner[x] += p[x];
                    }
                } else {
                    static const Work none(1 << 16, 0.f);
                    const float *in = y + AROUND < d.h ? luma[y + AROUND] : none.data(), *gone = y - AROUND > 0 ? luma[y - AROUND - 1] : none.data();
                    for (int x = 0; x < w; x++) inner[x] += in[x] - gone[x];
                }
                if (shared != j1 - j0 + 1) {
                    shared = j1 - j0 + 1;
                    for (int x = 0; x < w; x++) share[x] = d.gain / (float)(shared * (min(w - 1, x + AROUND) - max(0, x - AROUND) + 1));
                }
                // thirteen columns are three times four and one more
                for (int x = 0; x < n; x++) four[x] = sums[x] + sums[x + 1] + sums[x + 2] + sums[x + 3];
                float* __restrict o = around[y];
                for (int x = 0; x < w; x++) o[x] = stops((four[x] + four[x + 4] + four[x + 8] + sums[x + 12]) * share[x]);
            }
            around.end = max(around.end, end);
        }

        /** One row without its noise. The shading of this row must be in [shade]. */
        void cleanLuma(int row, float* __restrict o) {
            const float *luma = this->luma[row], *here = smooth[row], *green = greenshade[row], denoise = d.denoise, gain = d.noiseGain, mix = 0.3f + 0.35f * denoise;
            float* __restrict lost = change2.data();
            noiseRow(row, green, noise.data());
            for (int x = 0; x < w; x++) expected[x] = variance(here[x], noise[x], gain * green[x]);
            // where it is dark enough to be mostly noise, nothing of the untouched pixel stays: see MOSTLY_NOISE and GENTLE in Develop.kt
            for (int x = 0; x < w; x++) lost[x] = min(1.f, 16 * expected[x] / (here[x] * here[x] + 1e-12f));
            for (int x = 0; x < w; x++) limit[x] = 1 / (1.5f * (1 + lost[x] * lost[x] * lost[x] * lost[x]) * denoise * expected[x] + 1e-12f);
            float* to[] = {change.data()};
            likeLuma.luma(row, limit.data(), to);
            for (int x = 0; x < w; x++) o[x] = luma[x] + change[x] * (mix + (1 - mix) * lost[x]);
        }

        /** Takes the noise out of the night sky, as calm() in Develop.kt. */
        void calm(int row, int a, int z) {
            const Sky& s = *d.sky;
            const int n = z - a;
            Sky::row<8>(s.smooth, s.narrow, row, left, n, &expected[a]);
            Sky::row<Sky::CELL>(s.maps[0], s.wide, row, left, n, &own[a]);
            Sky::row<Sky::CELL>(s.maps[1], s.wide, row, left, n, &change[a]);
            Sky::row<Sky::CELL>(s.maps[2], s.wide, row, left, n, &change2[a]);
            const float least = 1 / d.gain, same = d.gain * d.gain / (s.rough + 1e-12f);
            const float *__restrict here = expected.data(), *__restrict light = own.data(), *__restrict red = change.data(), *__restrict blue = change2.data();
            float *__restrict L = line.data(), *__restrict Cr = cr.data(), *__restrict Cb = cb.data();
            for (int x = a; x < z; x++) {
                const float apart = light[x] * least - L[x], most = min(apart, 0.f), k = 0.85f * here[x] * (1 - smoothStep(9, 16, most * most * same));
                L[x] += apart * k;
                Cr[x] += (red[x] * least - Cr[x]) * k;
                Cb[x] += (blue[x] * least - Cb[x]) * k;
            }
        }

        /** Local tone: how much to brighten every pixel of a row. */
        void tone(int row, const float* L, int a, int z) {
            const float gain = d.gain;
            float* __restrict level = own.data();
            for (int x = a; x < z; x++) level[x] = stops(L[x] * gain);
            const int cell = grid->cell, first = (x0 + a) / cell;
            grid->row(row, first, (x0 + z - 1) / cell + 2, slice);
            float* along = change2.data();
            if (texture) {
                // as texture() in Develop.kt
                const float *up = around[max(0, row - AROUND)], *down = around[min(d.h - 1, row + AROUND)];
                auto stand = [&](int x, int left, int right) {
                    float low = min(min(up[left], up[right]), min(down[left], down[right])), high = max(max(up[left], up[right]), max(down[left], down[right]));
                    detail[x] = clamp(max(0.f, own[x] - high) + min(0.f, own[x] - low), -1.5f, 1);
                };
                int x = a;
                for (; x < min(AROUND, z); x++) stand(x, 0, min(w - 1, x + AROUND));
                for (const int end = min(z, w - AROUND); x < end; x++) stand(x, x - AROUND, x + AROUND);
                for (; x < z; x++) stand(x, x - AROUND, w - 1);
            }
            if (!d.haze.empty()) {
                const float* v = veil.data();
                d.hazeRow(d.haze, row, x0 + a, z - a, 1, &veil[a]);
                if (!d.nearLamp.empty()) d.hazeRow(d.nearLamp, row, x0 + a, z - a, 1, &beside[a]);
                for (int x = a; x < z; x++) level[x] = stops(L[x] * gain - v[x]);
            }
            for (int x = a; x < z;) {
                const int g = (x0 + x) / cell, end = min(z, (g + 1) * cell - x0);
                for (int i = x; i < end; i++) along[i] = (float)(x0 + i - g * cell) * (1.f / cell);
                ToneGrid::change(slice.data() + (size_t)2 * (g - first) * ToneGrid::BINS, end - x, &own[x], &along[x], &sum[x], &count[x]);
                x = end;
            }
            const float *__restrict own = this->own.data(), *__restrict sum = this->sum.data(), *__restrict count = this->count.data(), *__restrict apart = detail.data();
            float* __restrict o = lift.data();
            const float most = d.crisp, range = 1 / (d.whiteStops + 1);
#pragma clang loop vectorize(enable)
            for (int x = a; x < z; x++) {
                const float change = sum[x] / count[x];
                float t = clamp((own[x] + change + 1) * range, 0, 1);
                o[x] = gain * fastExp2(change + most * t * t * (3 - 2 * t) * apart[x]);
            }
        }

        void deliver(int row) {
            // only the inner part is delivered
            const int a = left - x0, z = right - x0;
            const float *Cr = cr.data(), *Cb = cb.data(), *L = line.data();
            memcpy(full.data(), fulls[row], (size_t)w * sizeof(float));
            if (clean) {
                widen(cleanR, row, cr.data());
                widen(cleanB, row, cb.data());
                cleanLuma(row, line.data());
                if (d.sky && d.sky->touches(row, left, right - left)) calm(row, a, z);
            } else {
                Cr = red[row];
                Cb = blue[row];
                L = luma[row];
            }
            if (grid) tone(row, L, a, z);
            if (d.daylight > 0 && max(veil[a], *std::max_element(veil.begin() + a, veil.begin() + z)) > 0.1f * d.strongestHaze) {
                // as Haze.daylightIn in Develop.kt: what the lens spreads beside a window and cannot be proven leaves with its color
                const float *__restrict v = veil.data(), *__restrict l = L, *__restrict inR = Cr, *__restrict inB = Cb;
                float *__restrict oR = likely.data(), *__restrict oB = limit.data();
                const float least = 1 / d.gain, gain = d.gain, hr = d.hazeRed * least, hb = d.hazeBlue * least, tr = d.towardRed, tb = d.towardBlue, most = 1 / d.strongestHaze, known = d.daylight, usual = d.usualLean;
                for (int x = a; x < z; x++) {
                    const float dr = inR[x] - hr * v[x], db = inB[x] - hb * v[x], lean = max(0.f, dr * tr + db * tb), own = max(l[x] - v[x] * least, 1e-6f), share = lean / own, hazy = v[x] / (l[x] * gain), limit = 0.75f + 0.25f * smoothStep(0.25f, 0.5f, hazy);
                    const float gone = known * smoothStep(0, 0.08f, share - usual) * smoothStep(0.2f, 0.55f, lean * lean / max(dr * dr + db * db, 1e-12f)) * smoothStep(0.1f, 0.3f, v[x] * most) * smoothStep(0.08f, 0.2f, hazy) * (1 - smoothStep(0, 0.3f, share - limit));
                    oR[x] = inR[x] + gone * (own * usual * tr - dr);
                    oB[x] = inB[x] + gone * (own * usual * tb - db);
                }
                Cr = oR;
                Cb = oB;
            }
            if (!d.skinNear.empty() && d.skinIn(row, left, right)) {
                // as in Develop.kt: skin loses most of a lamp's warmth again
                d.hazeRow(d.skinNear, row, left, z - a, 1, &sum[a]);
                const float *__restrict near = sum.data(), *__restrict v = veil.data(), *__restrict l = L, *__restrict inR = Cr, *__restrict inB = Cb;
                float *__restrict oR = change.data(), *__restrict oB = change2.data();
                const float least = 1 / d.gain, hr = d.hazeRed * least, hb = d.hazeBlue * least, reds = d.coolRed, blues = d.coolBlue, warmth = 1 / max(d.skinWarmth, 1e-3f), sr = d.skinRed, sb = d.skinBlue, size = 1 / max(sr * sr + sb * sb, 1e-6f);
                for (int x = a; x < z; x++) {
                    const float own = l[x] - v[x] * least, dr = inR[x] - hr * v[x], db = inB[x] - hb * v[x], base = own - (dr + db) * 0.25f;
                    const float yellower = max(0.f, dr * sb - db * sr), skin = 1 - smoothStep(0.02f, 0.11f, yellower * yellower * size / max(dr * dr + db * db, 1e-12f));
                    const float much = near[x] * skin * smoothStep(0.5f, 0.75f, (dr - db) / max(own, 1e-6f) * warmth);
                    oR[x] = inR[x] - (base + dr) * reds * much;
                    oB[x] = inB[x] + (base + db) * blues * much;
                }
                Cr = oR;
                Cb = oB;
            }
            uint16_t *__restrict R = &index[0], *__restrict G = &index[w], *__restrict B = &index[(size_t)2 * w];
            // copies, so the compiler knows they stay the same and can do several pixels at once
            const float *c = d.matrix, scale = 1 / d.white, brightest = d.white, darkest = d.blackPoint, least = 1 / d.gain, *fu = full.data(), *li = lift.data(), *ve = veil.data(), *be = beside.data();
            const float c0 = c[0], c1 = c[1], c2 = c[2], c3 = c[3], c4 = c[4], c5 = c[5], c6 = c[6], c7 = c[7], c8 = c[8];
            const float hr = d.hazeRed * least, hb = d.hazeBlue * least, whitens = 0.35f * d.hazeLamp;
            auto pixels = [&](auto lampTag) {
            constexpr bool lamp = decltype(lampTag)::value;
            for (int x = a; x < z; x++) {
                const float dr = Cr[x] - hr * ve[x], db = Cb[x] - hb * ve[x];
                float sum = (dr + db) * 0.25f, top = L[x] - sum + max(max(dr, db), 0.f), rec = 1 / fu[x];
                // as FADES in Develop.kt: pale warm light goes over into white earlier
                const float share = top * rec, warmth = (dr - db) * rec;
                // as in Develop.kt: a cream wall is low on both counts. Pale skin is kept by the cast, golden and olive skin by red minus blue
                float pale = clamp(min(min(4 * L[x] * li[x] - 1.8f, be[x]), min(10 * warmth, 4 * share - 5 * warmth)), 0, 1);
                float color;
                if constexpr (lamp) {
                    const float light = L[x] * li[x], own = max(L[x], 1e-6f);
                    const float skin = max(smoothStep(0.40f, 0.48f, (dr - db) / own), smoothStep(0.00f, 0.06f, (dr + db) / own));
                    pale *= 1 - skin;
                    color = clamp(min((1 - share) * (1 / 0.15f - (1 / 0.15f - 2) * pale), 1 - whitens * pale * (light - 1)), 0, 1);
                } else color = clamp((1 - share) * (1 / 0.15f - (1 / 0.15f - 2) * pale), 0, 1);
                color *= color * (3 - 2 * color);
                float g = L[x] - sum * color, r = dr * color + g, b = db * color + g;
                float lr = c0 * r + c1 * g + c2 * b, lg = c3 * r + c4 * g + c5 * b, lb = c6 * r + c7 * g + c8 * b;
                // pull out-of-range colors toward grey instead of clipping them to a wrong hue
                float y = max(0.f, 0.2126f * lr + 0.7152f * lg + 0.0722f * lb), low = min(lr, min(lg, lb));
                float q = low < 0 ? y / (y - low + 1e-20f) : 1.f;
                float k = li[x];
                const float Y = y;
                const float blown = smoothStep(0.9f, 1, L[x] * rec);
                k += max(0.f, brightest * rec - k) * blown;
                // as in Develop.kt: the color of the haze is gone already, so what is left has more than it seemed
                const float rest = max(0.f, 1 - (darkest / k + ve[x] * least) * (1 - blown) / max(y, 1e-6f));
                q *= min(1.f, 1.5f * rest);
                y *= rest;
                k *= scale;
                // the table has so many steps that the nearest one is exact to a third of a level
                R[x] = (uint16_t)(int)(std::sqrt(clamp((y + (lr - Y) * q) * k, 0, 1)) * (TONES - 1) + 0.5f);
                G[x] = (uint16_t)(int)(std::sqrt(clamp((y + (lg - Y) * q) * k, 0, 1)) * (TONES - 1) + 0.5f);
                B[x] = (uint16_t)(int)(std::sqrt(clamp((y + (lb - Y) * q) * k, 0, 1)) * (TONES - 1) + 0.5f);
            }
            };
            if (whitens > 0) pixels(std::true_type{});
            else pixels(std::false_type{});
            const int knee = (int)std::ceil(std::sqrt(KNEE / d.white) * (TONES - 1)), bits = d.rolledBits, half = 1 << (bits - 1);
            int32_t* o = d.out + (size_t)row * d.w + x0;
            const uint16_t *ready = d.ready.data(), *rolled = d.rolled.data(), *own = d.own.data(), *plain = d.plain.data();
            // what is bright mostly lies together, so the short way is open to every piece without anything bright
            for (int start = a; start < z; start += 64) {
                const int end = min(start + 64, z);
                uint16_t bright = 0;
                for (int x = start; x < end; x++) bright = max(bright, max(R[x], max(G[x], B[x])));
                if (bright <= knee) {
                    for (int x = start; x < end; x++) o[x] = ready[R[x]] << 20 | ready[G[x]] << 10 | ready[B[x]];
                    continue;
                }
                for (int x = start; x < end; x++) {
                    const uint32_t r = R[x], g = G[x], b = B[x], most = max(r, max(g, b)), k = rolled[most];
                    if (k == 0) {
                        o[x] = ready[r] << 20 | ready[g] << 10 | ready[b];
                        continue;
                    }
                    // bright colors keep most of their hue, see displayColor in Develop.kt
                    auto level = [&](uint32_t i) { return ((uint32_t)own[i] + plain[(i * k + half) >> bits]) >> 6; };
                    o[x] = (int32_t)(level(r) << 20 | level(g) << 10 | level(b));
                }
            }
        }
    };
};

// ---------------------------------------------------------------- final picture

static const float GRAIN = 0.42f;  // as in RenderPhoto.kt

static inline float hashed(int32_t x, int32_t y, int32_t seed) {
    uint32_t h = (uint32_t)x * 374761393u + (uint32_t)y * 668265263u + (uint32_t)seed * 1274126177u;
    h = (h ^ (h >> 13)) * 1274126177u;
    return (float)(int32_t)((h ^ (h >> 16)) & 0xffff) * (1 / 65535.f) - 0.5f;
}

static inline float grainAt(int x, int y, float each, int seed) {
    float fx = (0.8f * x + 0.6f * y) * each, fy = (0.8f * y - 0.6f * x) * each;
    float wx = std::floor(fx), wy = std::floor(fy), ax = fx - wx, ay = fy - wy;
    int x0 = (int)wx, y0 = (int)wy;
    ax *= ax * (3 - 2 * ax);
    ay *= ay * (3 - 2 * ay);
    float t = hashed(x0, y0, seed) * (1 - ax) + hashed(x0 + 1, y0, seed) * ax;
    float b = hashed(x0, y0 + 1, seed) * (1 - ax) + hashed(x0 + 1, y0 + 1, seed) * ax;
    return t * (1 - ay) + b * ay;
}

/** Applies a look, one row after another. Every step does a whole row, so the processor can do several pixels at once. */
struct Render {
    const int32_t* src;
    int srcW, srcH, tableSize, frameX, frameY, frameW, frameH;
    float amount, cell, vignette, grain, rough;
    int seed;
    const float* table;  // must have one number to spare at its end
    bool same;           // the untouched original has nothing to look up
    // light that falls on the film besides the picture, see Light.kt: all of red, then green, then blue
    const float* extra = nullptr;
    int lightW = 0, lightH = 0, lightCell = 1;
    int border = 0, borderLevel = 0;

    int outW() const { return frameW + 2 * border; }
    int outH() const { return frameH + 2 * border; }

    static bool isPlain(const float* table, int size) {
        for (int i = 0; i < 24; i++) if (size != 2 || table[i] != (float)(i / 3 >> i % 3 & 1)) return false;
        return true;
    }

    /** Working memory of one thread. */
    struct Lines {
        Work light[3], detail, x, y, z, noise;
        std::vector<int32_t> at;
        int have = -2;
        Work wide[2];  // two rows of the light map, as wide as the picture
        int shown[2] = {-1, -1};
        bool lit[2] = {};
        explicit Lines(const Render& r) : detail(r.frameW, 0.f), x(r.frameW), y(r.frameW), z(r.frameW), noise(r.frameW), at(r.frameW) {
            for (Work& l : light) l.resize(r.srcW + 2);
        }
    };

    void light(Work& a, int y) const {
        const int32_t* p = src + (size_t)min(max(y, 0), srcH - 1) * srcW;
        float* __restrict o = a.data() + 1;
        for (int x = 0; x < srcW; x++) o[x] = 0.2126f * (p[x] >> 20 & 1023) + 0.7152f * (p[x] >> 10 & 1023) + 0.0722f * (p[x] & 1023);
        o[-1] = o[0];
        o[srcW] = o[srcW - 1];
    }

    /** Row [y] of the light map for every pixel across. False when it is dark. */
    bool widen(int y, float* __restrict o) const {
        const size_t plane = (size_t)lightW * lightH;
        float most = 0;
        for (int c = 0; c < 3; c++) for (int i = 0; i < lightW; i++) most = max(most, extra[c * plane + (size_t)y * lightW + i]);
        if (most <= 0) return false;
        const float each = 1.f / lightCell;
        for (int c = 0; c < 3; c++) {
            const float* p = extra + c * plane + (size_t)y * lightW;
            float* __restrict to = o + (size_t)c * frameW;
            for (int x = 0; x < frameW; x++) {
                const float f = clamp((x + 0.5f) * each - 0.5f, 0, lightW - 1.f);
                const int i = (int)f, j = min(i + 1, lightW - 1);
                to[x] = p[i] + (p[j] - p[i]) * (f - i);
            }
        }
        return true;
    }

    void shine(int row, Lines& l, float* R, float* G, float* B) const {
        const float f = clamp((row + 0.5f) / lightCell - 0.5f, 0, lightH - 1.f), part = f - (int)f;
        const int up = (int)f, need[2] = {up, min(up + 1, lightH - 1)};
        if (l.shown[1] == need[0]) {
            std::swap(l.wide[0], l.wide[1]);
            std::swap(l.shown[0], l.shown[1]);
            std::swap(l.lit[0], l.lit[1]);
        }
        for (int k = 0; k < 2; k++) if (l.shown[k] != need[k]) {
            l.wide[k].resize((size_t)3 * frameW);
            l.lit[k] = widen(need[k], l.wide[k].data());
            if (!l.lit[k]) std::fill(l.wide[k].begin(), l.wide[k].end(), 0.f);
            l.shown[k] = need[k];
        }
        if (!l.lit[0] && !l.lit[1]) return;
        float* to[3] = {R, G, B};
        for (int c = 0; c < 3; c++) {
            const float *a = &l.wide[0][(size_t)c * frameW], *b = &l.wide[1][(size_t)c * frameW];
            float* __restrict o = to[c];
            for (int x = 0; x < frameW; x++) {
                const float more = a[x] + (b[x] - a[x]) * part, v = max(o[x], 0.f);
                // squares are close enough to linear light
                o[x] = more > 0 ? std::sqrt(v * v + more) : o[x];
            }
        }
    }

    /** As row(), with the border around it. */
    void framed(int y, Lines& l, float* R, float* G, float* B) const {
        if (border == 0) return row(y, l, R, G, B);
        const bool inside = y >= border && y < border + frameH;
        if (inside) row(y - border, l, R + border, G + border, B + border);
        for (float* c : {R, G, B}) {
            std::fill(c, c + (inside ? border : outW()), (float)borderLevel);
            if (inside) std::fill(c + border + frameW, c + outW(), (float)borderLevel);
        }
    }

    /** One row as red, green and blue from 0 to 255, not rounded and not yet limited. */
    void row(int row, Lines& l, float* __restrict R, float* __restrict G, float* __restrict B) const {
        const int sy = row + frameY, n = frameW;
        const int32_t* mid = src + (size_t)sy * srcW + frameX;
        for (int x = 0; x < n; x++) {
            R[x] = (float)(mid[x] >> 20 & 1023) * (1 / 1023.f);
            G[x] = (float)(mid[x] >> 10 & 1023) * (1 / 1023.f);
            B[x] = (float)(mid[x] & 1023) * (1 / 1023.f);
        }
        if (amount > 0) {
            if (l.have == sy - 1) {
                std::swap(l.light[0], l.light[1]);
                std::swap(l.light[1], l.light[2]);
                light(l.light[2], sy + 1);
            } else for (int k = 0; k < 3; k++) light(l.light[k], sy - 1 + k);
            l.have = sy;
            const float *a = &l.light[0][frameX + 1], *b = &l.light[1][frameX + 1], *d = &l.light[2][frameX + 1], strength = amount / 1023;
            for (int x = 0; x < n; x++) {
                const float around = (a[x] + d[x] + b[x - 1] + b[x + 1]) * 2 + a[x - 1] + a[x + 1] + d[x - 1] + d[x + 1];
                const float more = clamp((b[x] - around * (1 / 12.f)) * strength, -0.06f, 0.06f);
                R[x] += more;
                G[x] += more;
                B[x] += more;
            }
        }
        if (extra) shine(row, l, R, G, B);
        if (!same) lookUp(n, l, R, G, B);
        if (vignette > 0) {
            const float halfW = frameW / 2.f, halfH = frameH / 2.f, dy = (row + 0.5f - halfH) / halfH, each = 1 / halfW, most = 0.55f * vignette / 4;
            for (int x = 0; x < n; x++) {
                const float dx = (x + 0.5f - halfW) * each, q = dx * dx + dy * dy, k = 1 - most * q * q;
                R[x] *= k;
                G[x] *= k;
                B[x] *= k;
            }
        }
        float* __restrict add = l.noise.data();
        for (int x = 0; x < n; x++) add[x] = hashed(x + frameX, sy, seed);
        if (grain > 0) {
            const float strength = GRAIN * grain * 255, each = 1 / cell;
            for (int x = 0; x < n; x++) {
                const float v = 0.2126f * R[x] + 0.7152f * G[x] + 0.0722f * B[x];
                float speck = grainAt(x, row, each, seed + 1);
                if (rough != 0) speck = speck * (1 - 0.5f * rough) + 0.9f * rough * grainAt(x, row, each / 2.7f, seed + 7);
                add[x] += speck * strength * std::sqrt(max(0.f, 4 * v * (1 - v)));
            }
        }
        for (int x = 0; x < n; x++) {
            R[x] = R[x] * 255 + add[x];
            G[x] = G[x] * 255 + add[x];
            B[x] = B[x] * 255 + add[x];
        }
    }

    /** As CubeLut.sample(). */
    void lookUp(int n, Lines& l, float* __restrict R, float* __restrict G, float* __restrict B) const {
        typedef float V4 __attribute__((vector_size(16)));
        const int top = tableSize - 1, dy = tableSize * 3, dz = tableSize * dy;
        float *__restrict fx = l.x.data(), *__restrict fy = l.y.data(), *__restrict fz = l.z.data();
        int32_t* __restrict at = l.at.data();
        for (int x = 0; x < n; x++) {
            const float r = clamp(R[x], 0, 1) * top, g = clamp(G[x], 0, 1) * top, b = clamp(B[x], 0, 1) * top;
            const int i = min((int)r, top - 1), j = min((int)g, top - 1), k = min((int)b, top - 1);
            fx[x] = r - i;
            fy[x] = g - j;
            fz[x] = b - k;
            at[x] = k * dz + j * dy + i * 3;
        }
        auto load = [](const float* p) __attribute__((always_inline)) { V4 v; memcpy(&v, p, sizeof v); return v; };
        for (int x = 0; x < n; x++) {
            const float* p = table + at[x];
            V4 a = load(p), b = load(p + dy), c = load(p + dz), d = load(p + dz + dy);
            a += (load(p + 3) - a) * fx[x];
            b += (load(p + dy + 3) - b) * fx[x];
            c += (load(p + dz + 3) - c) * fx[x];
            d += (load(p + dz + dy + 3) - d) * fx[x];
            a += (b - a) * fy[x];
            c += (d - c) * fy[x];
            a += (c - a) * fz[x];
            R[x] = a[0];
            G[x] = a[1];
            B[x] = a[2];
        }
    }
};

// ---------------------------------------------------------------- JPEG

/**
 * Writes the picture file while the look is applied, on all cores. Android's own writer takes a finished picture and one core.
 * Every 16 rows start afresh with a restart marker, an ordinary part of the format, so they can be written side by side.
 * The tables are the ones from the standard and color has half the size, as in Android's files.
 */
struct Jpeg {
    typedef float V8 __attribute__((vector_size(32)));
    typedef int32_t I8 __attribute__((vector_size(32)));
    typedef int16_t S8 __attribute__((vector_size(16)));

    struct Huffman {
        uint8_t counts[16], values[162];
        int many = 0;
        uint32_t code[256] = {};  // the code shifted left by 8, and its length
        void build() {
            many = 0;
            uint32_t next = 0;
            for (int length = 1; length <= 16; length++, next <<= 1)
                for (int i = 0; i < counts[length - 1]; i++) code[values[many++]] = next++ << 8 | length;
        }
    };

    uint8_t zigzag[64];
    uint8_t quant[2][64];                   // in rows
    alignas(32) float scale[2][64];         // for coefficients in columns, as transform() leaves them
    uint64_t places[8][256];                // which zigzag places the used numbers of one column stand for
    uint8_t transposed[64];
    Huffman dc[2], ac[2];

    explicit Jpeg(int quality) {
        for (int i = 0, x = 0, y = 0; i < 64; i++) {
            zigzag[i] = (uint8_t)(y * 8 + x);
            transposed[i] = (uint8_t)(x * 8 + y);
            if ((x + y) % 2 == 0) {
                if (x == 7) y++;
                else if (y == 0) x++;
                else x++, y--;
            } else {
                if (y == 7) x++;
                else if (x == 0) y++;
                else x--, y++;
            }
        }
        memset(places, 0, sizeof places);
        for (int i = 0; i < 64; i++) for (int bits = 0; bits < 256; bits++)
            if (bits >> transposed[i] % 8 & 1) places[transposed[i] / 8][bits] |= 1ull << i;
        static const uint8_t light[64] = {16, 11, 10, 16, 24, 40, 51, 61, 12, 12, 14, 19, 26, 58, 60, 55, 14, 13, 16, 24, 40, 57, 69, 56, 14, 17, 22, 29, 51, 87, 80, 62,
                                          18, 22, 37, 56, 68, 109, 103, 77, 24, 35, 55, 64, 81, 104, 113, 92, 49, 64, 78, 87, 103, 121, 120, 101, 72, 92, 95, 98, 112, 100, 103, 99};
        static const uint8_t color[16] = {17, 18, 24, 47, 18, 21, 26, 66, 24, 26, 56, 99, 47, 66, 99, 99};
        static const float aan[8] = {1, 1.387039845f, 1.306562965f, 1.175875602f, 1, 0.785694958f, 0.541196100f, 0.275899379f};
        quality = min(max(quality, 1), 100);
        const int percent = quality < 50 ? 5000 / quality : 200 - 2 * quality;
        for (int t = 0; t < 2; t++) for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++) {
            const int base = t == 0 ? light[y * 8 + x] : x < 4 && y < 4 ? color[y * 4 + x] : 99;
            quant[t][y * 8 + x] = (uint8_t)min(max((base * percent + 50) / 100, 1), 255);
            scale[t][x * 8 + y] = 1 / (8 * aan[x] * aan[y] * quant[t][y * 8 + x]);
        }
        static const uint8_t counts[4][16] = {{0, 1, 5, 1, 1, 1, 1, 1, 1}, {0, 3, 1, 1, 1, 1, 1, 1, 1, 1, 1}, {0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 0x7d}, {0, 2, 1, 2, 4, 4, 3, 4, 7, 5, 4, 4, 0, 1, 2, 0x77}};
        static const uint8_t first[2][162] = {
            {0x01, 0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12, 0x21, 0x31, 0x41, 0x06, 0x13, 0x51, 0x61, 0x07, 0x22, 0x71, 0x14, 0x32, 0x81, 0x91, 0xa1, 0x08, 0x23, 0x42, 0xb1, 0xc1, 0x15, 0x52, 0xd1, 0xf0, 0x24, 0x33, 0x62, 0x72, 0x82, 0x09, 0x0a, 0x16, 0x17, 0x18, 0x19, 0x1a, 0x25, 0x26, 0x27, 0x28, 0x29, 0x2a},
            {0x00, 0x01, 0x02, 0x03, 0x11, 0x04, 0x05, 0x21, 0x31, 0x06, 0x12, 0x41, 0x51, 0x07, 0x61, 0x71, 0x13, 0x22, 0x32, 0x81, 0x08, 0x14, 0x42, 0x91, 0xa1, 0xb1, 0xc1, 0x09, 0x23, 0x33, 0x52, 0xf0, 0x15, 0x62, 0x72, 0xd1, 0x0a, 0x16, 0x24, 0x34, 0xe1, 0x25, 0xf1, 0x17, 0x18, 0x19, 0x1a, 0x26, 0x27, 0x28, 0x29, 0x2a}};
        for (int t = 0; t < 2; t++) {
            memcpy(dc[t].counts, counts[t], 16);
            for (int i = 0; i < 12; i++) dc[t].values[i] = (uint8_t)i;
            memcpy(ac[t].counts, counts[2 + t], 16);
            // the rare ones simply follow in order, leaving out what was listed already
            int n = t == 0 ? 50 : 52;
            memcpy(ac[t].values, first[t], 162);
            for (int v = 0x30; v < 0x100; v++) {
                const int size = v & 15;
                bool listed = size == 0 || size > 10;
                for (int i = 0; i < (t == 0 ? 50 : 52); i++) listed |= first[t][i] == v;
                if (!listed) ac[t].values[n++] = (uint8_t)v;
            }
            dc[t].build();
            ac[t].build();
        }
    }

    std::vector<uint8_t> header(int width, int height) const {
        std::vector<uint8_t> o = {0xff, 0xd8, 0xff, 0xe0, 0, 16, 'J', 'F', 'I', 'F', 0, 1, 1, 0, 0, 1, 0, 1, 0, 0};
        auto two = [&](int v) {
            o.push_back((uint8_t)(v >> 8));
            o.push_back((uint8_t)v);
        };
        for (int t = 0; t < 2; t++) {
            two(0xffdb);
            two(67);
            o.push_back((uint8_t)t);
            for (int i = 0; i < 64; i++) o.push_back(quant[t][zigzag[i]]);
        }
        two(0xffc0);
        two(17);
        o.push_back(8);
        two(height);
        two(width);
        for (int v : {3, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1}) o.push_back((uint8_t)v);
        for (int t = 0; t < 2; t++) for (int kind = 0; kind < 2; kind++) {
            const Huffman& h = kind ? ac[t] : dc[t];
            two(0xffc4);
            two(19 + h.many);
            o.push_back((uint8_t)(kind << 4 | t));
            o.insert(o.end(), h.counts, h.counts + 16);
            o.insert(o.end(), h.values, h.values + h.many);
        }
        two(0xffdd);
        two(4);
        two((width + 15) / 16);
        two(0xffda);
        two(12);
        for (int v : {3, 1, 0x00, 2, 0x11, 3, 0x11, 0, 63, 0}) o.push_back((uint8_t)v);
        return o;
    }

    /** Bits on their way to the file. */
    struct Writer {
        std::vector<uint8_t, Reuse<uint8_t>> data;
        size_t used = 0;
        uint64_t held = 0;
        int count = 0;

        void room(size_t n) { if (data.size() < used + n) data.resize(max(data.size() * 2, used + n)); }

        /** At most 32 bits at a time. */
        inline void put(uint32_t bits, int n) {
            held = held << n | bits;
            count += n;
            if (count < 32) return;
            count -= 32;
            const uint32_t w = (uint32_t)(held >> count);
            uint8_t* o = &data[used];
            // a byte of all ones must be followed by a zero, or it would look like a marker
            if ((w & 0x80808080u & ~(w + 0x01010101u)) == 0) {
                const uint32_t turned = __builtin_bswap32(w);
                memcpy(o, &turned, 4);
                used += 4;
            } else for (int k = 24; k >= 0; k -= 8) {
                const uint8_t b = (uint8_t)(w >> k);
                data[used++] = b;
                if (b == 0xff) data[used++] = 0;
            }
        }

        void finish() {
            // filled up with ones to a whole byte
            const int fill = (8 - count % 8) % 8;
            held = held << fill | ((1u << fill) - 1);
            count += fill;
            while (count > 0) {
                count -= 8;
                const uint8_t b = (uint8_t)(held >> count);
                data[used++] = b;
                if (b == 0xff) data[used++] = 0;
            }
        }
    };

    /** Eight cosine transforms side by side (Arai, Agui and Nakajima). */
    static inline __attribute__((always_inline)) void transform(V8* d) {
        const V8 a0 = d[0] + d[7], a7 = d[0] - d[7], a1 = d[1] + d[6], a6 = d[1] - d[6], a2 = d[2] + d[5], a5 = d[2] - d[5], a3 = d[3] + d[4], a4 = d[3] - d[4];
        const V8 b0 = a0 + a3, b3 = a0 - a3, b1 = a1 + a2, b2 = a1 - a2, z1 = (b2 + b3) * 0.707106781f;
        d[0] = b0 + b1;
        d[4] = b0 - b1;
        d[2] = b3 + z1;
        d[6] = b3 - z1;
        const V8 c0 = a4 + a5, c1 = a5 + a6, c2 = a6 + a7, z5 = (c0 - c2) * 0.382683433f, z2 = c0 * 0.541196100f + z5, z4 = c2 * 1.306562965f + z5, z3 = c1 * 0.707106781f;
        const V8 e0 = a7 + z3, e1 = a7 - z3;
        d[5] = e1 + z2;
        d[3] = e1 - z2;
        d[1] = e0 + z4;
        d[7] = e0 - z4;
    }

    static inline __attribute__((always_inline)) void transpose(V8* r) {
        V8 a[8], b[8];
        for (int i = 0; i < 4; i++) {
            a[2 * i] = __builtin_shufflevector(r[2 * i], r[2 * i + 1], 0, 8, 2, 10, 4, 12, 6, 14);
            a[2 * i + 1] = __builtin_shufflevector(r[2 * i], r[2 * i + 1], 1, 9, 3, 11, 5, 13, 7, 15);
        }
        for (int i = 0; i < 8; i += 4) for (int k = 0; k < 2; k++) {
            b[i + k] = __builtin_shufflevector(a[i + k], a[i + k + 2], 0, 1, 8, 9, 4, 5, 12, 13);
            b[i + k + 2] = __builtin_shufflevector(a[i + k], a[i + k + 2], 2, 3, 10, 11, 6, 7, 14, 15);
        }
        for (int i = 0; i < 4; i++) {
            r[i] = __builtin_shufflevector(b[i], b[i + 4], 0, 1, 2, 3, 8, 9, 10, 11);
            r[i + 4] = __builtin_shufflevector(b[i], b[i + 4], 4, 5, 6, 7, 12, 13, 14, 15);
        }
    }

    /** One block of 8x8 pixels around zero. */
    void block(const float* p, int stride, int table, int& before, Writer& out) const {
        V8 d[8];
        for (int y = 0; y < 8; y++) memcpy(&d[y], p + (size_t)y * stride, sizeof(V8));
        transform(d);
        transpose(d);
        transform(d);
        alignas(16) int16_t c[64];
        uint64_t used = 0;
        for (int i = 0; i < 8; i++) {
            V8 s;
            memcpy(&s, &scale[table][i * 8], sizeof s);
            // adding this much leaves the nearest whole number in the lowest bits
            const V8 moved = d[i] * s + 12582912.f;
            I8 bits;
            memcpy(&bits, &moved, sizeof bits);
            const S8 v = __builtin_convertvector(bits - 0x4b400000, S8);
            memcpy(&c[i * 8], &v, sizeof v);
#ifdef __aarch64__
            static const uint16_t WEIGHTS[8] = {1, 2, 4, 8, 16, 32, 64, 128};
            const int16x8_t n = vld1q_s16(&c[i * 8]);
            const int set = vaddvq_u16(vandq_u16(vtstq_s16(n, n), vld1q_u16(WEIGHTS)));
#else
            int set = 0;
            for (int k = 0; k < 8; k++) set |= (c[i * 8 + k] != 0) << k;
#endif
            used |= places[i][set];
        }
        const int value = c[0], change = value - before;
        before = value;
        number(dc[table].code, 0, change, out);
        const uint32_t* codes = ac[table].code;
        int last = 0;
        for (used &= ~1ull; used; used &= used - 1) {
            const int k = __builtin_ctzll(used);
            int run = k - last - 1;
            for (last = k; run > 15; run -= 16) out.put(codes[0xf0] >> 8, codes[0xf0] & 255);
            number(codes, run << 4, c[transposed[k]], out);
        }
        if (last < 63) out.put(codes[0] >> 8, codes[0] & 255);
    }

    static inline void number(const uint32_t* codes, int run, int v, Writer& out) {
        const int size = v ? 32 - __builtin_clz((uint32_t)std::abs(v)) : 0;
        const uint32_t code = codes[run | size];
        out.put(code >> 8 << size | ((uint32_t)(v + (v >> 31)) & ((1u << size) - 1)), (int)(code & 255) + size);
    }

    /** The whole file. */
    static std::vector<Writer> encode(const Render& r, int quality, std::vector<uint8_t>& header) {
        const Jpeg jpeg(quality);
        header = jpeg.header(r.outW(), r.outH());
        const int across = (r.outW() + 15) / 16, down = (r.outH() + 15) / 16, wide = across * 16, half = wide / 2;
        std::vector<Writer> parts(down);
        parallel(down, 2, [&](int from, int until) {
            Render::Lines lines(r);
            Work rows((size_t)3 * wide), Y((size_t)wide * 16), Cb((size_t)half * 8), Cr((size_t)half * 8), sums((size_t)3 * wide);
            for (int part = from; part < until; part++) {
                for (int y = 0; y < 16; y++) {
                    const int row = part * 16 + y;
                    float *R = &rows[0], *G = &rows[wide], *B = &rows[(size_t)2 * wide], *__restrict o = &Y[(size_t)y * wide];
                    // beyond the last row and column the last one goes on
                    if (row < r.outH()) {
                        r.framed(row, lines, R, G, B);
                        for (float* c : {R, G, B}) {
                            for (int x = 0; x < r.outW(); x++) c[x] = clamp(c[x], 0, 255);
                            for (int x = r.outW(); x < wide; x++) c[x] = c[r.outW() - 1];
                        }
                    }
                    for (int x = 0; x < wide; x++) o[x] = 0.299f * R[x] + 0.587f * G[x] + 0.114f * B[x] - 128;
                    if (y % 2 == 0) {
                        memcpy(sums.data(), rows.data(), rows.size() * sizeof(float));
                        continue;
                    }
                    const float *r0 = &sums[0], *g0 = &sums[wide], *b0 = &sums[(size_t)2 * wide];
                    float *__restrict cb = &Cb[(size_t)(y / 2) * half], *__restrict cr = &Cr[(size_t)(y / 2) * half];
                    for (int x = 0; x < half; x++) {
                        const float red = r0[2 * x] + r0[2 * x + 1] + R[2 * x] + R[2 * x + 1], green = g0[2 * x] + g0[2 * x + 1] + G[2 * x] + G[2 * x + 1];
                        const float blue = b0[2 * x] + b0[2 * x + 1] + B[2 * x] + B[2 * x + 1];
                        cb[x] = (-0.168735892f * red - 0.331264108f * green + 0.5f * blue) * 0.25f;
                        cr[x] = (0.5f * red - 0.418687589f * green - 0.081312411f * blue) * 0.25f;
                    }
                }
                Writer& out = parts[part];
                out.data.resize((size_t)wide * 16);
                int light = 0, blue = 0, red = 0;
                for (int x = 0; x < across; x++) {
                    out.room(6 * 64 * 8);
                    for (int k = 0; k < 4; k++) jpeg.block(&Y[(size_t)(k / 2) * 8 * wide + x * 16 + k % 2 * 8], wide, 0, light, out);
                    jpeg.block(&Cb[x * 8], half, 1, blue, out);
                    jpeg.block(&Cr[x * 8], half, 1, red, out);
                }
                out.room(16);
                out.finish();
                out.data[out.used++] = 0xff;
                out.data[out.used++] = part == down - 1 ? 0xd9 : (uint8_t)(0xd0 + part % 8);
            }
        });
        return parts;
    }
};

// ---------------------------------------------------------------- glow map, as Light.kt

/** java.util.Random, so a leak from C++ is the same leak as from Kotlin. */
struct JavaRandom {
    uint64_t seed;
    explicit JavaRandom(int64_t s) : seed(((uint64_t)s ^ 0x5DEECE66DULL) & ((1ULL << 48) - 1)) {}
    int next(int bits) {
        seed = (seed * 0x5DEECE66DULL + 0xBULL) & ((1ULL << 48) - 1);
        return (int)(seed >> (48 - bits));
    }
    int nextInt(int bound) {
        const int m = bound - 1;
        int r = next(31);
        if ((bound & m) == 0) return (int)(((int64_t)bound * r) >> 31);
        for (int u = r; u - (r = u % bound) + m < 0; u = next(31)) {}
        return r;
    }
    float nextFloat() { return next(24) / (float)(1 << 24); }
};

static int lightCell(int frameW, int frameH) {
    return max(1, (int)std::floor(max(frameW, frameH) / 510.f + 0.5f));
}

/** Three plain averages in a row, as blurred() in Light.kt. */
static void lightBlur(Floats& from, int w, int h, int reach) {
    Floats to(from.size());
    auto pass = [&](int lines, int length, int stride, int next) {
        for (int line = 0; line < lines; line++) {
            const int start = line * next;
            auto at = [&](int i) { return from[start + min(max(i, 0), length - 1) * stride]; };
            float sum = 0;
            for (int i = -reach; i <= reach; i++) sum += at(i);
            for (int i = 0; i < length; i++) {
                to[start + i * stride] = sum / (2 * reach + 1);
                sum += at(i + reach + 1) - at(i - reach);
            }
        }
        from.swap(to);
    };
    for (int n = 0; n < 3; n++) {
        pass(h, w, 1, w);
        pass(w, h, w, 1);
    }
}

/** How much of each square is glaringly bright, from 0 to 1. Empty when nothing is. As brightSpots() in Light.kt. */
static Floats lightSpots(const int32_t* src, int srcW, int frameX, int frameY, int frameW, int frameH, int cell, int w, int h) {
    Floats out((size_t)w * h, 0.f);
    const int step = cell >= 4 ? 2 : 1;
    const float bright = 0.9f;
    parallel(h, 16, [&](int from, int until) {
        for (int j = from; j < until; j++)
            for (int y = j * cell; y < min((j + 1) * cell, frameH); y += step) {
                const int32_t* line = src + (size_t)(y + frameY) * srcW + frameX;
                for (int x = 0; x < frameW; x += step) {
                    const int32_t v = line[x];
                    const int r = v >> 20 & 1023, g = v >> 10 & 1023, b = v & 1023;
                    const int light = max(max(r, g), b) * 4 + r + 2 * g + b;
                    if (light <= 8 * 1023 * bright) continue;
                    const float e = (light / (8 * 1023.f) - bright) / (1.f - bright);
                    out[(size_t)j * w + x / cell] += e * e;
                }
            }
    });
    bool any = false;
    for (float v : out) any |= v != 0;
    if (!any) return {};
    for (int j = 0; j < h; j++)
        for (int i = 0; i < w; i++) {
            const int high = (min((j + 1) * cell, frameH) - j * cell + step - 1) / step;
            int wide = 0;
            for (int x = (i * cell + step - 1) / step * step; x < min((i + 1) * cell, frameW); x += step) wide++;
            out[(size_t)j * w + i] /= max(1, high * wide);
        }
    return out;
}

/** Light that came in through a gap at one side of the camera, as addLeak() in Light.kt. */
static void lightLeak(Floats& out, int w, int h, float strength, int seed) {
    JavaRandom rnd((int64_t)seed * 7919);
    const int side = rnd.nextInt(4);
    const float center = 0.15f + 0.7f * rnd.nextFloat();
    const float spread = 0.2f + 0.25f * rnd.nextFloat();
    const float reach = 0.07f + 0.08f * rnd.nextFloat();
    const float slope = 0.5f * (rnd.nextFloat() - 0.5f);
    static const float LEAK[3] = {1.f, 0.3f, 0.06f};
    const size_t plane = (size_t)w * h;
    for (int j = 0; j < h; j++)
        for (int i = 0; i < w; i++) {
            const float x = (i + 0.5f) / w, y = (j + 0.5f) / h;
            const float along = side < 2 ? y : x;
            const float edge = side == 0 ? x : side == 1 ? 1.f - x : side == 2 ? y : 1.f - y;
            const float away = max(0.f, edge + slope * (along - center) * 0.3f);
            const float off = (along - center) / spread;
            const float v = strength * (std::exp(-away / reach - off * off) - 0.02f);
            if (v > 0) for (int c = 0; c < 3; c++) out[c * plane + (size_t)j * w + i] += v * LEAK[c];
        }
}

/** Blur, glow and leak from the bright-spot map. Does not read the packed frame. */
static Floats lightFromSpots(Floats spots, int w, int h, float glow, float leak, int seed) {
    if (spots.empty() && leak <= 0) return {};
    Floats out((size_t)3 * w * h, 0.f);
    if (!spots.empty()) {
        Floats near = spots, far = spots;
        lightBlur(near, w, h, 1);
        lightBlur(far, w, h, 6);
        static const float GLOW[3] = {1.f, 0.35f, 0.08f};
        const size_t plane = (size_t)w * h;
        for (size_t i = 0; i < plane; i++) {
            const float g = 0.7f * near[i] + 0.3f * far[i] - spots[i];
            if (g <= 1e-4f) continue;
            const float v = 0.5f * glow * 1.3f * g / (g + 0.3f);
            for (int c = 0; c < 3; c++) out[c * plane + i] = v * GLOW[c];
        }
    }
    if (leak > 0) lightLeak(out, w, h, leak, seed);
    return out;
}

/**
 * Halation and light leaks, as lightFor() in Light.kt. Empty when there is nothing to add.
 * Reads the packed frame in place.
 */
static Floats lightFor(const int32_t* src, int srcW, int frameX, int frameY, int frameW, int frameH, float glow, float leak, int seed) {
    const int cell = lightCell(frameW, frameH);
    const int w = (frameW + cell - 1) / cell, h = (frameH + cell - 1) / cell;
    Floats spots = glow <= 0 ? Floats{} : lightSpots(src, srcW, frameX, frameY, frameW, frameH, cell, w, h);
    return lightFromSpots(std::move(spots), w, h, glow, leak, seed);
}

// ---------------------------------------------------------------- Java side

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

/** Blur as a lens makes it, as blurred() in LensBlur.kt. */
extern "C" JNIEXPORT void JNICALL Java_com_xlab_core_NativeImage_lensBlur(
    JNIEnv* env, jclass, jintArray source, jint width, jint height, jfloatArray near, jint nearW, jint nearH, jfloat most, jint shape, jfloat lights, jfloatArray ways, jintArray target) {
    typedef float V4 __attribute__((vector_size(16)));
    try {
        PoolUser user;
        FloatArg nearA(env, near), wayA(env, ways);
        IntArg in(env, source), out(env, target, true);
        const int32_t* p = in.p;
        const int count = env->GetArrayLength(ways) / 3;
        struct Level { int w, h; std::vector<V4> v; };
        std::vector<Level> levels(4);
        for (int l = 0; l < 4; l++) {
            const int pw = l ? levels[l - 1].w : width, ph = l ? levels[l - 1].h : height;
            levels[l].w = max(1, pw / 2), levels[l].h = max(1, ph / 2);
            levels[l].v.resize((size_t)levels[l].w * levels[l].h);
            Level& a = levels[l];
            parallel(a.h, 16, [&](int from, int until) {
                for (int y = from; y < until; y++) for (int x = 0; x < a.w; x++) {
                    V4 sum = {0, 0, 0, 0};
                    for (int k = 0; k < 4; k++) {
                        const int sx = min(2 * x + k % 2, pw - 1), sy = min(2 * y + k / 2, ph - 1);
                        if (l) { sum += levels[l - 1].v[(size_t)sy * pw + sx]; continue; }
                        const int32_t c = p[(size_t)sy * pw + sx];
                        const float r = (c >> 20 & 1023) / 1023.f, g = (c >> 10 & 1023) / 1023.f, b = (c & 1023) / 1023.f;
                        const float t = clamp((max(r, max(g, b)) - 0.7f) / 0.3f, 0, 1), f = 1 + 14 * lights * t * t * t;
                        sum += V4{r * r * f, g * g * f, b * b * f, f};
                    }
                    a.v[(size_t)y * a.w + x] = sum * 0.25f;
                }
            });
        }
        auto away = [&](float x, float y) {
            const float fx = clamp(x * nearW / width - 0.5f, 0, nearW - 1), fy = clamp(y * nearH / height - 0.5f, 0, nearH - 1);
            const int x0 = (int)fx, y0 = (int)fy, x1 = min(x0 + 1, nearW - 1), y1 = min(y0 + 1, nearH - 1);
            const float *n = nearA.p, a = fx - x0;
            const float t = n[y0 * nearW + x0] + (n[y0 * nearW + x1] - n[y0 * nearW + x0]) * a, l = n[y1 * nearW + x0] + (n[y1 * nearW + x1] - n[y1 * nearW + x0]) * a;
            return t + (l - t) * (fy - y0);
        };
        const float apart = 1.77f / std::sqrt((float)count), half = max(width, height) / 2.f;
        const int bw = levels[0].w, bh = levels[0].h;
        std::vector<V4> soft((size_t)bw * bh);
        parallel(bh, 8, [&](int from, int until) {
            for (int y = from; y < until; y++) for (int x = 0; x < bw; x++) {
                const float cx = 2 * x + 1, cy = 2 * y + 1, own = away(cx, cy), r = own * most;
                V4& o = soft[(size_t)y * bw + x];
                if (r < 0.6f) { o = levels[0].v[(size_t)y * bw + x]; continue; }
                const float step = r * apart;
                const int l = step < 3 ? 0 : step < 6 ? 1 : step < 12 ? 2 : 3;
                const Level& a = levels[l];
                const float size = (float)(2 << l), ex = (cx - width / 2.f) / half, ey = (cy - height / 2.f) / half;
                V4 sum = {0, 0, 0, 0};
                float all = 0;
                for (int k = 0; k < count; k++) {
                    const float ux = wayA.p[3 * k], uy = wayA.p[3 * k + 1];
                    float w = wayA.p[3 * k + 2];
                    if (shape == 4) { const float qx = ux + 0.8f * ex, qy = uy + 0.8f * ey; if (qx * qx + qy * qy > 1) continue; }
                    const float sx = cx + ux * r, sy = cy + uy * r;
                    const float d = std::sqrt(ux * ux + uy * uy) * r, reach = away(sx, sy) * most;
                    if (reach < r) w *= clamp((reach - d) / (0.15f * r) + 1, 0.f, 1.f);
                    if (w <= 0) continue;
                    const float fx = clamp(sx / size - 0.5f, 0, a.w - 1), fy = clamp(sy / size - 0.5f, 0, a.h - 1);
                    const int x0 = (int)fx, y0 = (int)fy, x1 = min(x0 + 1, a.w - 1), y1 = min(y0 + 1, a.h - 1);
                    const V4 *t = &a.v[(size_t)y0 * a.w], *b = &a.v[(size_t)y1 * a.w];
                    const float ax = fx - x0, ay = fy - y0;
                    const V4 top = t[x0] + (t[x1] - t[x0]) * ax, low = b[x0] + (b[x1] - b[x0]) * ax;
                    sum += (top + (low - top) * ay) * w;
                    all += w;
                }
                o = all > 0 ? sum / all : levels[0].v[(size_t)y * bw + x];
            }
        });
        parallel(height, 16, [&](int from, int until) {
            for (int y = from; y < until; y++) for (int x = 0; x < width; x++) {
                const size_t i = (size_t)y * width + x;
                const float t = clamp((away(x + 0.5f, y + 0.5f) * most - 0.6f) / 1.4f, 0, 1), much = t * t * (3 - 2 * t);
                if (much <= 0) { out.p[i] = p[i]; continue; }
                const float fx = clamp((x + 0.5f) / 2 - 0.5f, 0, bw - 1), fy = clamp((y + 0.5f) / 2 - 0.5f, 0, bh - 1);
                const int x0 = (int)fx, y0 = (int)fy, x1 = min(x0 + 1, bw - 1), y1 = min(y0 + 1, bh - 1);
                const V4 *a = &soft[(size_t)y0 * bw], *b = &soft[(size_t)y1 * bw];
                const V4 top = a[x0] + (a[x1] - a[x0]) * (fx - x0), low = b[x0] + (b[x1] - b[x0]) * (fx - x0), c = top + (low - top) * (fy - y0);
                auto mix = [&](int shift, float light) {
                    const float old = (p[i] >> shift & 1023) / 1023.f;
                    return (int32_t)(clamp(old + (std::sqrt(max(0.f, light / c[3])) - old) * much, 0, 1) * 1023 + 0.5f);
                };
                out.p[i] = mix(20, c[0]) << 20 | mix(10, c[1]) << 10 | mix(0, c[2]);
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

// ---------------------------------------------------------------- detail of the editor, as DetailWork.kt

struct Field {
    int w, h;
    Floats v;
    Field(int w, int h) : w(w), h(h), v((size_t)w * h) {}
};

static void smoothed(const Field& from, Field& to, Field& tmp, int step) {
    const int w = from.w, h = from.h;
    for (int y = 0; y < h; y++) {
        const float* p = &from.v[(size_t)y * w];
        float* o = &tmp.v[(size_t)y * w];
        auto edge = [&](int x) {
            o[x] = 0.375f * p[x] + 0.25f * (p[max(x - step, 0)] + p[min(x + step, w - 1)]) + 0.0625f * (p[max(x - 2 * step, 0)] + p[min(x + 2 * step, w - 1)]);
        };
        const int a = min(2 * step, w), b = max(a, w - 2 * step);
        for (int x = 0; x < a; x++) edge(x);
        for (int x = a; x < b; x++) o[x] = 0.375f * p[x] + 0.25f * (p[x - step] + p[x + step]) + 0.0625f * (p[x - 2 * step] + p[x + 2 * step]);
        for (int x = b; x < w; x++) edge(x);
    }
    for (int y = 0; y < h; y++) {
        auto row = [&](int j) { return &tmp.v[(size_t)min(max(j, 0), h - 1) * w]; };
        const float *c = row(y), *a1 = row(y - step), *b1 = row(y + step), *a2 = row(y - 2 * step), *b2 = row(y + 2 * step);
        float* o = &to.v[(size_t)y * w];
        for (int x = 0; x < w; x++) o[x] = 0.375f * c[x] + 0.25f * (a1[x] + b1[x]) + 0.0625f * (a2[x] + b2[x]);
    }
}

static void blurred(const Field& from, Field& to, Field& tmp, float size) {
    const int reach = (int)std::ceil(2.5f * size), w = from.w, h = from.h;
    std::vector<float> k(reach + 1);
    float sum = 0;
    for (int i = 0; i <= reach; i++) { k[i] = std::exp(-0.5f * i * i / (size * size)); sum += i ? 2 * k[i] : k[i]; }
    for (float& f : k) f /= sum;
    for (int y = 0; y < h; y++) {
        const float* p = &from.v[(size_t)y * w];
        float* o = &tmp.v[(size_t)y * w];
        const int a = min(reach, w), b = max(a, w - reach);
        for (int x = 0; x < w; x++) o[x] = k[0] * p[x];
        for (int i = 1; i <= reach; i++) {
            const float f = k[i];
            for (int x = 0; x < a; x++) o[x] += f * (p[max(x - i, 0)] + p[min(x + i, w - 1)]);
            for (int x = a; x < b; x++) o[x] += f * (p[x - i] + p[x + i]);
            for (int x = b; x < w; x++) o[x] += f * (p[max(x - i, 0)] + p[min(x + i, w - 1)]);
        }
    }
    for (int y = 0; y < h; y++) {
        float* o = &to.v[(size_t)y * w];
        const float* c = &tmp.v[(size_t)y * w];
        for (int x = 0; x < w; x++) o[x] = k[0] * c[x];
        for (int i = 1; i <= reach; i++) {
            const float f = k[i], *a = &tmp.v[(size_t)max(y - i, 0) * w], *b = &tmp.v[(size_t)min(y + i, h - 1) * w];
            for (int x = 0; x < w; x++) o[x] += f * (a[x] + b[x]);
        }
    }
}

template <class Limit>
static void calmed(Field& c, int levels, float size, Limit limit) {
    Field kept(c.w, c.h), next(c.w, c.h), tmp(c.w, c.h);
    std::fill(kept.v.begin(), kept.v.end(), 0.f);
    const float first = max(0.f, -std::log2(size));
    const size_t n = (size_t)c.w * c.h;
    for (int j = 0; j < levels; j++) {
        smoothed(c, next, tmp, 1 << j);
        const float t = limit(first + j, j), tt = t * t * t * t + 1e-20f;
        float *a = c.v.data(), *b = next.v.data(), *k = kept.v.data();
        for (size_t i = 0; i < n; i++) {
            const float d = a[i] - b[i];
            const float dd = d * d * d * d;
            k[i] += d * (dd / (dd + tt));
        }
        std::swap(c.v, next.v);
    }
    for (size_t i = 0; i < n; i++) c.v[i] += kept.v[i];
}

/** A map of LocalLight.kt between its points, for one row. */
struct MapRow {
    const float *slope, *level;
    int w, h, cell;
    Floats a, b;
    MapRow(const float* slope, const float* level, int w, int h, int cell) : slope(slope), level(level), w(w), h(h), cell(cell), a(w + 1), b(w + 1) {}
    void row(int y) {
        const float fy = clamp((y + 0.5f) / cell - 0.5f, 0, h - 1);
        const int y0 = (int)fy, y1 = min(y0 + 1, h - 1);
        for (int i = 0; i <= w; i++) {
            const int c = min(i, w - 1);
            a[i] = slope[y0 * w + c] + (slope[y1 * w + c] - slope[y0 * w + c]) * (fy - y0);
            b[i] = level[y0 * w + c] + (level[y1 * w + c] - level[y0 * w + c]) * (fy - y0);
        }
    }
    float at(int x, float high) const {
        const float fx = clamp((x + 0.5f) / cell - 0.5f, 0, w - 1);
        const int i = (int)fx;
        const float t = fx - i;
        return clamp((a[i] + (a[i + 1] - a[i]) * t) * high + b[i] + (b[i + 1] - b[i]) * t, 0, 1);
    }
};

/** Noise, sharpness, texture, clarity and haze. source and target have to be two arrays. */
extern "C" JNIEXPORT void JNICALL Java_com_xlab_core_NativeImage_detail(
    JNIEnv* env, jclass, jintArray source, jint width, jint height, jint left, jint top, jint right, jint bottom, jfloatArray numbers,
    jfloatArray slope, jfloatArray level, jfloatArray veilSlope, jfloatArray veilLevel, jint mapW, jint mapH, jint cell, jintArray target) {
    try {
        PoolUser user;
        FloatArg n(env, numbers), sl(env, slope), le(env, level), vs(env, veilSlope), vl(env, veilLevel);
        IntArg in(env, source), out(env, target, true);
        const float noise = n.p[0], noiseDetail = n.p[1], colorNoise = n.p[2], colorSmooth = n.p[3], sharpen = n.p[4], radius = max(0.3f, n.p[5]), fineness = n.p[6],
                    masking = n.p[7], texture = n.p[8], size = n.p[9], clarity = n.p[10], haze = n.p[11], noiseContrast = n.p[13], colorDetail = n.p[14];
        const bool show = n.p[12] > 0, sharp = sharpen > 0 || show;
        const float fineSize = max(0.3f, size), coarseSize = max(0.6f, 4 * size);
        int reach = 0;
        if (sharp) reach = (int)std::ceil(2.5f * radius) + 1;
        if (texture != 0) reach = max(reach, (int)std::ceil(2.5f * coarseSize));
        if (noise > 0) reach += 14;
        if (colorNoise > 0) reach = max(reach, 30);
        parallel(bottom - top, 64, [&](int first, int last) {
            const int y0 = top + first, rows = last - first, w = right - left + 2 * reach, h = rows + 2 * reach;
            Field y(w, h), u(w, h), b(w, h);
            for (int j = 0; j < h; j++) {
                const jint* line = in.p + (size_t)min(max(y0 - reach + j, 0), height - 1) * width;
                for (int i = 0; i < w; i++) {
                    const int32_t c = line[min(max(left - reach + i, 0), width - 1)];
                    const float R = (c >> 20 & 1023) / 1023.f, B = (c & 1023) / 1023.f, L = 0.25f * R + 0.5f * ((c >> 10 & 1023) / 1023.f) + 0.25f * B;
                    const size_t k = (size_t)j * w + i;
                    y.v[k] = L, u.v[k] = R - L, b.v[k] = B - L;
                }
            }
            if (noise > 0) calmed(y, 3, size, [&](float octave, int l) { return 0.028f * noise * std::pow(0.6f, octave) * (l == 0 ? 1.3f - 0.8f * noiseDetail : 1.05f - 0.5f * noiseContrast); });
            if (colorNoise > 0) for (Field* c : {&u, &b}) calmed(*c, 4, size, [&](float octave, int l) { return 0.07f * colorNoise * std::pow(0.5f + 0.4f * colorSmooth, octave) * (l == 0 ? 1.3f - 0.6f * colorDetail : 1.f); });
            Field tmp(w, h), near(sharp ? w : 1, sharp ? h : 1), fine(texture != 0 ? w : 1, texture != 0 ? h : 1), coarse(fine.w, fine.h);
            if (sharp) blurred(y, near, tmp, radius);
            if (texture != 0) blurred(y, fine, tmp, fineSize), blurred(y, coarse, tmp, coarseSize);
            MapRow around(sl.p, le.p, clarity != 0 ? mapW : 1, mapH, cell), veil(vs.p, vl.p, haze != 0 ? mapW : 1, mapH, cell);
            const float most = 0.03f + 0.12f * fineness;
            auto soft = [](float v, float m) { return v / (1 + std::fabs(v) / m); };
            auto put = [](float v) { return (int32_t)(clamp(v, 0, 1) * 1023 + 0.5f); };
            for (int j = 0; j < rows; j++) {
                if (clarity != 0) around.row(y0 + j);
                if (haze != 0) veil.row(y0 + j);
                const jint* line = in.p + (size_t)(y0 + j) * width;
                jint* to = out.p + (size_t)(y0 + j) * width;
                for (int x = left; x < right; x++) {
                    const size_t k = (size_t)(j + reach) * w + x - left + reach;
                    const int32_t c = line[x];
                    const float high = max(c >> 20 & 1023, max(c >> 10 & 1023, c & 1023)) / 1023.f, L = y.v[k];
                    float add = 0;
                    if (sharp) {
                        float edge = 1;
                        if (masking > 0) {
                            const float dx = near.v[k + 1] - near.v[k - 1], dy = near.v[k + w] - near.v[k - w];
                            const float t = clamp(std::sqrt(dx * dx + dy * dy) / (0.05f * masking) - 0.5f, 0, 1);
                            edge = t * t * (3 - 2 * t);
                        }
                        if (show) {
                            to[x] = put(edge) << 20 | put(edge) << 10 | put(edge);
                            continue;
                        }
                        add += 1.6f * sharpen * edge * soft(L - near.v[k], most);
                    }
                    if (texture != 0) add += (texture > 0 ? 1.3f : 0.9f) * texture * soft(fine.v[k] - coarse.v[k], 0.15f);
                    if (clarity != 0) add += (clarity > 0 ? 1.1f : 0.8f) * clarity * (high - around.at(x, high)) * 4 * L * (1 - L);
                    float r = L + add + u.v[k], g = L + add - 0.5f * (u.v[k] + b.v[k]), bl = L + add + b.v[k];
                    if (haze != 0) {
                        const float v = veil.at(x, high);
                        if (haze > 0) {
                            const float q = 0.45f * haze * v;
                            r = (r - q) / (1 - q), g = (g - q) / (1 - q), bl = (bl - q) / (1 - q);
                        } else {
                            const float q = -0.5f * haze * (0.6f + 0.4f * v);
                            r += (0.88f - r) * q, g += (0.88f - g) * q, bl += (0.88f - bl) * q;
                        }
                    }
                    to[x] = put(r) << 20 | put(g) << 10 | put(bl);
                }
            }
        });
    } catch (...) {
        raise(env);
    }
}

/** Highlights and Shadows of the editor, as locallyLit() in LocalLight.kt. source and target may be the same array. */
extern "C" JNIEXPORT void JNICALL Java_com_xlab_core_NativeImage_localLight(
    JNIEnv* env, jclass, jintArray source, jint width, jint height, jfloatArray slope, jfloatArray level, jint mapW, jint mapH, jint cell, jfloatArray gains, jintArray target) {
    try {
        PoolUser user;
        FloatArg sl(env, slope), le(env, level), k(env, gains);
        const int steps = env->GetArrayLength(gains) - 2;
        IntArg in(env, source), out(env, target, true);
        // where each column lies between the points of the map
        std::vector<int> left(width);
        Floats part(width);
        for (int x = 0; x < width; x++) {
            const float fx = clamp((x + 0.5f) / cell - 0.5f, 0, mapW - 1);
            left[x] = (int)fx;
            part[x] = fx - left[x];
        }
        parallel(height, 32, [&](int from, int until) {
            // the two maps between their rows, with one more point so that the last one has a neighbour
            Floats a(mapW + 1), b(mapW + 1);
            for (int y = from; y < until; y++) {
                const float fy = clamp((y + 0.5f) / cell - 0.5f, 0, mapH - 1);
                const int y0 = (int)fy, y1 = min(y0 + 1, mapH - 1);
                for (int i = 0; i <= mapW; i++) {
                    const int c = min(i, mapW - 1);
                    const float a0 = sl.p[y0 * mapW + c], b0 = le.p[y0 * mapW + c];
                    a[i] = a0 + (sl.p[y1 * mapW + c] - a0) * (fy - y0);
                    b[i] = b0 + (le.p[y1 * mapW + c] - b0) * (fy - y0);
                }
                const jint* line = in.p + (size_t)y * width;
                jint* to = out.p + (size_t)y * width;
                for (int x = 0; x < width; x++) {
                    const int32_t v = line[x];
                    const float R = (v >> 20 & 1023) / 1023.f, G = (v >> 10 & 1023) / 1023.f, B = (v & 1023) / 1023.f;
                    const float high = max(R, max(G, B)), low = min(R, min(G, B));
                    const int i = left[x];
                    const float t = part[x];
                    const float at = clamp((a[i] + (a[i + 1] - a[i]) * t) * high + b[i] + (b[i + 1] - b[i]) * t, 0, 1) * steps;
                    const int s = (int)at;
                    const float more = k.p[s] + (k.p[s + 1] - k.p[s]) * (at - s) - 1;
                    const float share = (1 + more) / (1 + high * more), dark = low * (1 + more) / (1 + low * more);
                    const float bend = high - low < 1e-5f ? share : (high * share - dark) / (high - low);
                    const float times = (bend + share) / 2, plus = (dark - bend * low) / 2;
                    auto put = [&](float c) { return (int32_t)(clamp(c * times + plus, 0, 1) * 1023 + 0.5f); };
                    to[x] = put(R) << 20 | put(G) << 10 | put(B);
                }
            }
        });
    } catch (...) {
        raise(env);
    }
}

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
