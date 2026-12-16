#include <android/log.h>
#include <dobby.h>
#include <jni.h>
#include <sys/mman.h>
#include <sys/system_properties.h>
#include <unistd.h>

#include <atomic>
#include <cerrno>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <string_view>
#include <vector>

#include "include/lsplant.hpp"
#include "xdl_prefix.h"

#ifndef LOG_TAG
#define LOG_TAG "VX_LSPlant"
#endif

#define VX_LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define VX_LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define VX_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

std::mutex g_init_mutex;
std::atomic<bool> g_init_attempted{false};
std::atomic<bool> g_init_succeeded{false};
std::string g_last_error;
std::vector<std::string> g_missing_symbols;
std::atomic<int> g_hook_failures{0};
std::atomic<int> g_last_mprotect_errno{0};

constexpr uintptr_t AlignDown(uintptr_t x, uintptr_t n) {
    return x & ~(n - 1);
}

constexpr uintptr_t AlignUp(uintptr_t x, uintptr_t n) {
    return (x + (n - 1)) & ~(n - 1);
}

bool MakeRangeRwx(void *addr, size_t len) {
    long page_size_long = sysconf(_SC_PAGESIZE);
    if (page_size_long <= 0) {
        page_size_long = 4096;
    }
    uintptr_t page_size = static_cast<uintptr_t>(page_size_long);
    uintptr_t start = AlignDown(reinterpret_cast<uintptr_t>(addr), page_size);
    uintptr_t end = AlignUp(reinterpret_cast<uintptr_t>(addr) + len, page_size);
    if (end <= start) {
        end = start + page_size;
    }
    if (::mprotect(reinterpret_cast<void *>(start), end - start,
                   PROT_READ | PROT_WRITE | PROT_EXEC) != 0) {
        g_last_mprotect_errno.store(errno, std::memory_order_release);
        return false;
    }
    return true;
}

void *InlineHooker(void *target, void *hooker) {
    if (!target || !hooker) {
        g_hook_failures.fetch_add(1, std::memory_order_relaxed);
        return nullptr;
    }
    long page_size_long = sysconf(_SC_PAGESIZE);
    size_t page_size = page_size_long > 0 ? static_cast<size_t>(page_size_long) : 4096U;
    MakeRangeRwx(target, page_size);
    dobby_dummy_func_t origin_call = nullptr;
    int status = DobbyHook(target, reinterpret_cast<dobby_dummy_func_t>(hooker), &origin_call);
    if (status == 0 && origin_call != nullptr) {
        return reinterpret_cast<void *>(origin_call);
    }
    g_hook_failures.fetch_add(1, std::memory_order_relaxed);
    VX_LOGW("DobbyHook failed for target=%p status=%d mprotect_errno=%d",
            target, status, g_last_mprotect_errno.load(std::memory_order_acquire));
    return nullptr;
}

bool InlineUnhooker(void *func) {
    if (!func) {
        return false;
    }
    return DobbyDestroy(func) == 0;
}

int QueryDeviceApiLevel() {
    char prop_value[PROP_VALUE_MAX] = {0};
    if (__system_property_get("ro.build.version.sdk", prop_value) <= 0) {
        return 0;
    }
    return std::atoi(prop_value);
}

const char *GetCompileTimeAbi() {
#if defined(__aarch64__)
    return "arm64-v8a";
#elif defined(__arm__)
    return "armeabi-v7a";
#elif defined(__x86_64__)
    return "x86_64";
#elif defined(__i386__)
    return "x86";
#else
    return "unknown";
#endif
}

bool TryDisableHiddenApiEnforcement(void *art_handle) {
    int sdk_int = QueryDeviceApiLevel();
    if (sdk_int > 0 && sdk_int < 28) {
        return true;
    }
    if (!art_handle) {
        return false;
    }
    void **runtime_instance_ptr = reinterpret_cast<void **>(
        xdl_sym(art_handle, "_ZN3art7Runtime9instance_E", nullptr));
    if (!runtime_instance_ptr) {
        runtime_instance_ptr = reinterpret_cast<void **>(
            xdl_dsym(art_handle, "_ZN3art7Runtime9instance_E", nullptr));
    }
    if (!runtime_instance_ptr || !*runtime_instance_ptr) {
        return false;
    }
    using SetPolicyFn = void (*)(void *, int);
    SetPolicyFn set_policy = reinterpret_cast<SetPolicyFn>(
        xdl_sym(art_handle,
                "_ZN3art7Runtime28SetHiddenApiEnforcementPolicyENS_9hiddenapi17EnforcementPolicyE",
                nullptr));
    if (!set_policy) {
        set_policy = reinterpret_cast<SetPolicyFn>(
            xdl_dsym(art_handle,
                     "_ZN3art7Runtime28SetHiddenApiEnforcementPolicyENS_9hiddenapi17EnforcementPolicyE",
                     nullptr));
    }
    if (!set_policy) {
        return false;
    }
    set_policy(*runtime_instance_ptr, 0 /* EnforcementPolicy::kDisabled */);
    VX_LOGI("Disabled ART hidden API enforcement natively on API %d", sdk_int);
    return true;
}

bool InitializeLsplantLocked(JNIEnv *env, int expected_sdk_int) {
    if (g_init_succeeded.load(std::memory_order_acquire)) {
        return true;
    }

    g_init_attempted.store(true, std::memory_order_release);
    g_missing_symbols.clear();
    g_last_error.clear();
    g_hook_failures.store(0, std::memory_order_release);
    g_last_mprotect_errno.store(0, std::memory_order_release);

    if (!env) {
        g_last_error = "JNIEnv is null";
        return false;
    }

    int runtime_sdk = QueryDeviceApiLevel();
    if (expected_sdk_int > 0 && runtime_sdk > 0 && expected_sdk_int != runtime_sdk) {
        VX_LOGW("expectedSdkInt=%d differs from ro.build.version.sdk=%d", expected_sdk_int,
                runtime_sdk);
    }

    std::unique_ptr<void, decltype(&xdl_close)> art{xdl_open("libart.so", XDL_DEFAULT), xdl_close};
    if (!art) {
        g_last_error = "xdl_open(\"libart.so\") failed on ABI ";
        g_last_error += GetCompileTimeAbi();
        g_last_error += " (API ";
        g_last_error += std::to_string(runtime_sdk > 0 ? runtime_sdk : expected_sdk_int);
        g_last_error += ")";
        VX_LOGE("%s", g_last_error.c_str());
        return false;
    }

    TryDisableHiddenApiEnforcement(art.get());

    lsplant::InitInfo init_info{
        .inline_hooker = InlineHooker,
        .inline_unhooker = InlineUnhooker,
        .art_symbol_resolver =
            [&](std::string_view symbol) -> void * {
            std::string sym_str(symbol);
            void *addr = xdl_sym(art.get(), sym_str.c_str(), nullptr);
            if (!addr) {
                addr = xdl_dsym(art.get(), sym_str.c_str(), nullptr);
            }
            if (!addr && g_missing_symbols.size() < 32) {
                g_missing_symbols.push_back(sym_str);
            }
            return addr;
        },
        .art_symbol_prefix_resolver =
            [&](std::string_view symbol) -> void * {
            std::string sym_str(symbol);
            void *addr = xdl_sym(art.get(), sym_str.c_str(), nullptr);
            if (!addr) {
                addr = xdl_dsym_prefix(art.get(), sym_str.c_str(), nullptr);
            }
            if (!addr && g_missing_symbols.size() < 32) {
                g_missing_symbols.push_back("prefix:" + sym_str);
            }
            return addr;
        },
        .generated_class_name = "LSPHooker_",
        .generated_source_name = "LSPHooker",
        .generated_field_name = "hooker",
        .generated_method_name = "{target}",
    };

    bool ok = lsplant::Init(env, init_info);
    if (!ok) {
        g_init_succeeded.store(false, std::memory_order_release);
        int api_to_report = runtime_sdk > 0 ? runtime_sdk : expected_sdk_int;
        int hook_failures = g_hook_failures.load(std::memory_order_acquire);
        int mprotect_err = g_last_mprotect_errno.load(std::memory_order_acquire);
        g_last_error = "lsplant::Init failed on API ";
        g_last_error += std::to_string(api_to_report);
        g_last_error += " (";
        g_last_error += GetCompileTimeAbi();
        g_last_error += ")";
        if (hook_failures > 0) {
            g_last_error += "; DobbyHook failed count=" + std::to_string(hook_failures);
            if (mprotect_err != 0) {
                g_last_error += " (mprotect errno=" + std::to_string(mprotect_err) + ": ";
                g_last_error += std::strerror(mprotect_err);
                g_last_error += ")";
            }
        }
        if (!g_missing_symbols.empty()) {
            g_last_error += "; unresolved ART symbols sampled: ";
            size_t limit = g_missing_symbols.size() < 6 ? g_missing_symbols.size() : 6;
            for (size_t i = 0; i < limit; ++i) {
                if (i > 0) g_last_error += ", ";
                g_last_error += g_missing_symbols[i];
            }
        }
        VX_LOGE("%s", g_last_error.c_str());
        return false;
    }

    g_init_succeeded.store(true, std::memory_order_release);
    g_last_error.clear();
    VX_LOGI("lsplant::Init succeeded on API %d (%s)",
            runtime_sdk > 0 ? runtime_sdk : expected_sdk_int, GetCompileTimeAbi());
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void * /*reserved*/) {
    JNIEnv *env = nullptr;
    if (!vm || vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK || !env) {
        return JNI_ERR;
    }
    return JNI_VERSION_1_6;
}

JNIEXPORT jboolean JNICALL
Java_com_lody_virtual_sandxposed_backend_LsplantNative_nativeExemptHiddenApis(JNIEnv *, jclass) {
    std::lock_guard<std::mutex> lock(g_init_mutex);
    std::unique_ptr<void, decltype(&xdl_close)> art{xdl_open("libart.so", XDL_DEFAULT), xdl_close};
    return TryDisableHiddenApiEnforcement(art.get()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_lody_virtual_sandxposed_backend_LsplantNative_nativeInitialize(JNIEnv *env, jclass,
                                                                        jint expected_sdk_int) {
    std::lock_guard<std::mutex> lock(g_init_mutex);
    return InitializeLsplantLocked(env, static_cast<int>(expected_sdk_int)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_lody_virtual_sandxposed_backend_LsplantNative_nativeIsInitialized(JNIEnv *, jclass) {
    return g_init_succeeded.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_lody_virtual_sandxposed_backend_LsplantNative_nativeGetLastError(JNIEnv *env, jclass) {
    std::lock_guard<std::mutex> lock(g_init_mutex);
    if (g_last_error.empty()) {
        return nullptr;
    }
    return env->NewStringUTF(g_last_error.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_lody_virtual_sandxposed_backend_LsplantNative_nativeGetRuntimeAbi(JNIEnv *env, jclass) {
    return env->NewStringUTF(GetCompileTimeAbi());
}

JNIEXPORT jint JNICALL
Java_com_lody_virtual_sandxposed_backend_LsplantNative_nativeGetRuntimeApiLevel(JNIEnv *, jclass) {
    return static_cast<jint>(QueryDeviceApiLevel());
}

JNIEXPORT jobject JNICALL
Java_com_lody_virtual_sandxposed_backend_LsplantNative_nativeHookMethod(JNIEnv *env, jclass,
                                                                        jobject target_method,
                                                                        jobject hooker_object,
                                                                        jobject callback_method) {
    if (!g_init_succeeded.load(std::memory_order_acquire)) {
        std::lock_guard<std::mutex> lock(g_init_mutex);
        g_last_error = "nativeHookMethod called before successful lsplant::Init";
        return nullptr;
    }
    if (!target_method || !hooker_object || !callback_method) {
        std::lock_guard<std::mutex> lock(g_init_mutex);
        g_last_error = "nativeHookMethod received null argument";
        return nullptr;
    }
    g_hook_failures.store(0, std::memory_order_release);
    jobject backup = lsplant::Hook(env, target_method, hooker_object, callback_method);
    if (!backup) {
        std::lock_guard<std::mutex> lock(g_init_mutex);
        int hook_failures = g_hook_failures.load(std::memory_order_acquire);
        g_last_error = "lsplant::Hook returned null backup method";
        if (hook_failures > 0) {
            g_last_error += " (inline hook failures=" + std::to_string(hook_failures) + ")";
        }
    }
    return backup;
}

JNIEXPORT jboolean JNICALL
Java_com_lody_virtual_sandxposed_backend_LsplantNative_nativeUnhookMethod(JNIEnv *env, jclass,
                                                                          jobject target_method) {
    if (!g_init_succeeded.load(std::memory_order_acquire) || !target_method) {
        return JNI_FALSE;
    }
    return lsplant::UnHook(env, target_method) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_lody_virtual_sandxposed_backend_LsplantNative_nativeIsHooked(JNIEnv *env, jclass,
                                                                        jobject target_method) {
    if (!g_init_succeeded.load(std::memory_order_acquire) || !target_method) {
        return JNI_FALSE;
    }
    return lsplant::IsHooked(env, target_method) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_lody_virtual_sandxposed_backend_LsplantNative_nativeDeoptimize(JNIEnv *env, jclass,
                                                                          jobject method) {
    if (!g_init_succeeded.load(std::memory_order_acquire) || !method) {
        return JNI_FALSE;
    }
    return lsplant::Deoptimize(env, method) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_lody_virtual_sandxposed_backend_LsplantNative_nativeMakeClassInheritable(JNIEnv *env,
                                                                                  jclass,
                                                                                  jclass target) {
    if (!g_init_succeeded.load(std::memory_order_acquire) || !target) {
        return JNI_FALSE;
    }
    return lsplant::MakeClassInheritable(env, target) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_lody_virtual_sandxposed_backend_LsplantNative_nativeMakeDexFileTrusted(JNIEnv *env,
                                                                                 jclass,
                                                                                 jobject cookie) {
    if (!g_init_succeeded.load(std::memory_order_acquire) || !cookie) {
        return JNI_FALSE;
    }
    return lsplant::MakeDexFileTrusted(env, cookie) ? JNI_TRUE : JNI_FALSE;
}

}  // extern "C"
