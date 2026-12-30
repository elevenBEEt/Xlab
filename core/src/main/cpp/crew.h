// Working memory that is handed on, threads, and the time each step takes.
#pragma once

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
