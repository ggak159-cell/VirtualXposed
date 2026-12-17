#pragma once

#include <jni.h>
#include <parallel_hashmap/phmap.h>
#include <sys/system_properties.h>

#include <array>
#include <cstdlib>
#include <list>
#include <mutex>
#include <shared_mutex>
#include <utility>

#include "include/lsplant.hpp"
#include "include/utils/hook_helper.hpp"
#include "include/utils/jni_helper.hpp"
#include "include/utils/type_traits.hpp"
#include "logging.hpp"

namespace lsplant {

namespace art {
class ArtMethod;
namespace mirror {
class Class;
}
namespace dex {
class ClassDef {};
}  // namespace dex

}  // namespace art

template <class K, class V, class Hash = phmap::priv::hash_default_hash<K>,
          class Eq = phmap::priv::hash_default_eq<K>,
          class Alloc = phmap::priv::Allocator<phmap::priv::Pair<const K, V>>, size_t N = 4>
using SharedHashMap = phmap::parallel_flat_hash_map<K, V, Hash, Eq, Alloc, N, std::shared_mutex>;

template <class T, class Hash = phmap::priv::hash_default_hash<T>,
          class Eq = phmap::priv::hash_default_eq<T>, class Alloc = phmap::priv::Allocator<T>,
          size_t N = 4>
using SharedHashSet = phmap::parallel_flat_hash_set<T, Hash, Eq, Alloc, N, std::shared_mutex>;

constexpr int kSdkLollipop = 21;
constexpr int kSdkLollipopMr1 = 22;
constexpr int kSdkMarshmallow = 23;
constexpr int kSdkNougat = 24;
constexpr int kSdkNougatMr1 = 25;
constexpr int kSdkOreo = 26;
constexpr int kSdkOreoMr1 = 27;
constexpr int kSdkPie = 28;
constexpr int kSdkQ = 29;
constexpr int kSdkR = 30;
constexpr int kSdkS = 31;
constexpr int kSdkSv2 = 32;
constexpr int kSdkTiramisu = 33;
constexpr int kSdkUpsideDownCake = 34;
constexpr int kSdkVanillaIceCream = 35;
constexpr int kSdkBaklava = 36;
constexpr int kSdkCinnamonBun = 37;

[[gnu::const]] inline auto GetAndroidApiLevel() {
    static auto kApiLevel = [] {
        std::array<char, PROP_VALUE_MAX> prop_value;
        __system_property_get("ro.build.version.sdk", prop_value.data());
        return std::atoi(prop_value.data());
    }();
    [[assume(kApiLevel >= __ANDROID_API__)]];
    return kApiLevel;
}

inline auto IsJavaDebuggable(JNIEnv *env) {
    static auto kDebuggable = [&env]() {
        auto sdk_int = GetAndroidApiLevel();
        if (sdk_int < kSdkPie) {
            return false;
        }
        jclass runtime_class = env->FindClass("dalvik/system/VMRuntime");
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            runtime_class = nullptr;
        }
        if (!runtime_class) {
            LOGD("Failed to find VMRuntime");
            return false;
        }
        ScopedLocalRef<jclass> runtime_class_ref(env, runtime_class);
        jmethodID get_runtime_method =
            env->GetStaticMethodID(runtime_class_ref.get(), "getRuntime", "()Ldalvik/system/VMRuntime;");
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            get_runtime_method = nullptr;
        }
        if (!get_runtime_method) {
            LOGD("Failed to find VMRuntime.getRuntime()");
            return false;
        }
        jmethodID is_debuggable_method =
            env->GetMethodID(runtime_class_ref.get(), "isJavaDebuggable", "()Z");
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            is_debuggable_method = nullptr;
        }
        if (!is_debuggable_method) {
            LOGD("VMRuntime.isJavaDebuggable() not available; assuming non-debuggable");
            return false;
        }
        jobject runtime = env->CallStaticObjectMethod(runtime_class_ref.get(), get_runtime_method);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            runtime = nullptr;
        }
        if (!runtime) {
            LOGD("Failed to get VMRuntime instance");
            return false;
        }
        ScopedLocalRef<jobject> runtime_ref(env, runtime);
        bool is_debuggable = env->CallBooleanMethod(runtime_ref.get(), is_debuggable_method);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            is_debuggable = false;
        }
        LOGD("java runtime debuggable %s", is_debuggable ? "true" : "false");
        return is_debuggable;
    }();
    return kDebuggable;
}

constexpr auto kPointerSize = sizeof(void *);

SharedHashMap<art::ArtMethod *, std::pair<jobject, art::ArtMethod *>> hooked_methods_;

SharedHashMap<const art::dex::ClassDef *, phmap::flat_hash_set<art::ArtMethod *>> hooked_classes_;

SharedHashSet<art::ArtMethod *> deoptimized_methods_set_;

SharedHashMap<const art::dex::ClassDef *, phmap::flat_hash_set<art::ArtMethod *>>
    deoptimized_classes_;

SharedHashSet<art::ArtMethod *> proxied_backup_methods_;

std::list<std::pair<art::ArtMethod *, art::ArtMethod *>> jit_movements_;
std::shared_mutex jit_movements_lock_;

inline art::ArtMethod *IsHooked(art::ArtMethod *art_method, bool including_backup = false) {
    art::ArtMethod *backup = nullptr;
    hooked_methods_.if_contains(art_method, [&backup, &including_backup](const auto &it) {
        if (including_backup || it.second.first) backup = it.second.second;
    });
    return backup;
}

inline art::ArtMethod *IsBackup(art::ArtMethod *art_method) {
    art::ArtMethod *backup = nullptr;
    hooked_methods_.if_contains(art_method, [&backup](const auto &it) {
        if (!it.second.first) backup = it.second.second;
    });
    return backup;
}

inline bool IsDeoptimized(art::ArtMethod *art_method) {
    return deoptimized_methods_set_.contains(art_method);
}

inline std::list<std::pair<art::ArtMethod *, art::ArtMethod *>> GetJitMovements() {
    std::unique_lock lk(jit_movements_lock_);
    return std::move(jit_movements_);
}

inline void RecordHooked(art::ArtMethod *target, const art::dex::ClassDef *class_def,
                         jobject reflected_backup, art::ArtMethod *backup) {
    hooked_classes_.lazy_emplace_l(
        class_def, [&target](auto &it) { it.second.emplace(target); },
        [&class_def, &target](const auto &ctor) {
            ctor(class_def, phmap::flat_hash_set<art::ArtMethod *>{target});
        });
    hooked_methods_.insert({std::make_pair(target, std::make_pair(reflected_backup, backup)),
                            std::make_pair(backup, std::make_pair(nullptr, target))});
}

inline void RecordDeoptimized(const art::dex::ClassDef *class_def, art::ArtMethod *art_method) {
    {
        deoptimized_classes_[class_def].emplace(art_method);
    }
    deoptimized_methods_set_.insert(art_method);
}

inline void RecordJitMovement(art::ArtMethod *target, art::ArtMethod *backup) {
    std::unique_lock lk(jit_movements_lock_);
    jit_movements_.emplace_back(target, backup);
}
}  // namespace lsplant
