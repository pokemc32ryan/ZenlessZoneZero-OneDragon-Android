#include "il2cpp_resolver.h"
#include "memory_utils.h"

#include <android/log.h>
#include <cstring>
#include <dlfcn.h>

#define LOG_TAG "ZZZDesktopMode"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace zzz {

namespace {

using fn_domain_get = Il2CppDomain* (*)();
using fn_thread_attach = Il2CppThread* (*)(Il2CppDomain*);
using fn_thread_detach = void (*)(Il2CppThread*);
using fn_domain_get_assemblies = const Il2CppAssembly** (*)(const Il2CppDomain*, size_t*);
using fn_assembly_get_image = const Il2CppImage* (*)(const Il2CppAssembly*);
using fn_image_get_name = const char* (*)(const Il2CppImage*);
using fn_image_get_class_count = size_t (*)(const Il2CppImage*);
using fn_image_get_class = Il2CppClass* (*)(const Il2CppImage*, size_t);
using fn_class_from_name = Il2CppClass* (*)(const Il2CppImage*, const char*, const char*);
using fn_class_get_method_from_name = const MethodInfo* (*)(Il2CppClass*, const char*, int);
using fn_class_get_methods = const MethodInfo* (*)(Il2CppClass*, void**);
using fn_method_get_name = const char* (*)(const MethodInfo*);
using fn_string_new = Il2CppString* (*)(const char*);
using fn_resolve_icall = void* (*)(const char*);

fn_domain_get p_domain_get = nullptr;
fn_thread_attach p_thread_attach = nullptr;
fn_thread_detach p_thread_detach = nullptr;
fn_domain_get_assemblies p_domain_get_assemblies = nullptr;
fn_assembly_get_image p_assembly_get_image = nullptr;
fn_image_get_name p_image_get_name = nullptr;
fn_image_get_class_count p_image_get_class_count = nullptr;
fn_image_get_class p_image_get_class = nullptr;
fn_class_from_name p_class_from_name = nullptr;
fn_class_get_method_from_name p_class_get_method_from_name = nullptr;
fn_class_get_methods p_class_get_methods = nullptr;
fn_method_get_name p_method_get_name = nullptr;
fn_string_new p_string_new = nullptr;
fn_resolve_icall p_resolve_icall = nullptr;

// Fallback function pointers for HoYoverse obfuscated builds (libunity.so)
using fn_unity_get_class = Il2CppClass* (*)(const char* image_name, const char* namespaze, const char* name);
using fn_unity_find_method = const MethodInfo* (*)(Il2CppClass* klass, const char* name, int args_count, int check_base, void* arg_types);
fn_unity_get_class p_unity_get_class = nullptr;
fn_unity_find_method p_unity_find_method = nullptr;

// Minimal prefix layout of Unity's MethodInfo across IL2CPP versions:
// void* methodPointer; (at offset 0)
struct MethodInfoStub {
    void* methodPointer;
};

} // namespace

bool Il2CppResolver::ready_ = false;

bool Il2CppResolver::Initialize() {
    if (ready_) return true;

    ModuleInfo il2cpp_mod = FindModule("libil2cpp.so");
    if (!il2cpp_mod.base) {
        return false;
    }

    void* handle = dlopen("libil2cpp.so", RTLD_NOLOAD);
    auto resolve = [handle](const char* sym) -> void* {
        if (handle) {
            if (void* p = dlsym(handle, sym)) return p;
        }
        return FindModuleSymbol("libil2cpp.so", sym);
    };

    p_domain_get = reinterpret_cast<fn_domain_get>(resolve("il2cpp_domain_get"));
    p_thread_attach = reinterpret_cast<fn_thread_attach>(resolve("il2cpp_thread_attach"));
    p_thread_detach = reinterpret_cast<fn_thread_detach>(resolve("il2cpp_thread_detach"));
    p_domain_get_assemblies = reinterpret_cast<fn_domain_get_assemblies>(resolve("il2cpp_domain_get_assemblies"));
    p_assembly_get_image = reinterpret_cast<fn_assembly_get_image>(resolve("il2cpp_assembly_get_image"));
    p_image_get_name = reinterpret_cast<fn_image_get_name>(resolve("il2cpp_image_get_name"));
    p_image_get_class_count = reinterpret_cast<fn_image_get_class_count>(resolve("il2cpp_image_get_class_count"));
    p_image_get_class = reinterpret_cast<fn_image_get_class>(resolve("il2cpp_image_get_class"));
    p_class_from_name = reinterpret_cast<fn_class_from_name>(resolve("il2cpp_class_from_name"));
    p_class_get_method_from_name = reinterpret_cast<fn_class_get_method_from_name>(resolve("il2cpp_class_get_method_from_name"));
    p_class_get_methods = reinterpret_cast<fn_class_get_methods>(resolve("il2cpp_class_get_methods"));
    p_method_get_name = reinterpret_cast<fn_method_get_name>(resolve("il2cpp_method_get_name"));
    p_string_new = reinterpret_cast<fn_string_new>(resolve("il2cpp_string_new"));
    p_resolve_icall = reinterpret_cast<fn_resolve_icall>(resolve("il2cpp_resolve_icall"));

    if (!p_domain_get || !p_domain_get_assemblies || !p_assembly_get_image ||
        !p_class_from_name || !p_class_get_method_from_name) {
        // Fallback for HoYoverse Android builds where libil2cpp.so obfuscates exports:
        // libunity.so deobfuscates il2cpp_get_api_table into its .bss at known offsets.
        ModuleInfo unity_mod = FindModule("libunity.so");
        if (unity_mod.base) {
            auto read_bss_fn = [unity_base = unity_mod.base](uintptr_t off) -> void* {
                return *reinterpret_cast<void* const*>(unity_base + off);
            };
            auto try_unity_offsets = [&](uintptr_t bss1, uintptr_t bss2, uintptr_t bss3,
                                         uintptr_t cls_off, uintptr_t mtd_off) -> bool {
                void* f1 = read_bss_fn(bss1);
                void* f2 = read_bss_fn(bss2);
                void* f3 = read_bss_fn(bss3);
                if (!f1 || !f2 || !f3) {
                    return false;
                }
                static int wait_ticks = 0;
                if (++wait_ticks < 15) {
                    // Give ScriptingManager a few seconds to finish loading assemblies
                    return false;
                }
                p_unity_get_class = reinterpret_cast<fn_unity_get_class>(unity_mod.base + cls_off);
                p_unity_find_method = reinterpret_cast<fn_unity_find_method>(unity_mod.base + mtd_off);
                if (p_unity_get_class("UnityEngine.CoreModule", "UnityEngine", "Time") != nullptr) {
                    ready_ = true;
                    LOGI("Il2CppResolver initialized via libunity.so fallback (unity_base=0x%lx, cls=0x%lx, mtd=0x%lx)",
                         static_cast<unsigned long>(unity_mod.base),
                         static_cast<unsigned long>(cls_off),
                         static_cast<unsigned long>(mtd_off));
                    return true;
                }
                p_unity_get_class = nullptr;
                p_unity_find_method = nullptr;
                return false;
            };

            if (try_unity_offsets(0x1ad3b58, 0x1ad3b60, 0x1ad3b68, 0xa49698, 0xa433c4)) {
                return true;
            }
            if (try_unity_offsets(0x1ae52c8, 0x1ae55a8, 0x1ae55b8, 0xa3cfe4, 0xa3c8a8)) {
                return true;
            }
            return false;
            return false;
        }
    }

    if (!p_domain_get || !p_domain_get_assemblies ||
        !p_class_from_name || !p_class_get_method_from_name) {
        LOGE("libil2cpp.so mapped at 0x%lx, but missing core IL2CPP exports (domain_get=%p)",
             static_cast<unsigned long>(il2cpp_mod.base), p_domain_get);
        return false;
    }

    auto* dom = p_domain_get();
    if (!dom) {
        // IL2CPP VM not initialized yet
        return false;
    }

    size_t test_cnt = 0;
    const auto** test_asms = p_domain_get_assemblies(dom, &test_cnt);
    LOGI("IL2CPP Domain=%p, assemblies=%p, count=%zu", dom, test_asms, test_cnt);
    if (test_asms && test_cnt > 0 && p_image_get_name) {
        const char* n0 = p_image_get_name(reinterpret_cast<const Il2CppImage*>(test_asms[0]));
        LOGI("  asm[0] name via 0x1ae53f0: %s", n0 ? n0 : "(null)");
    }

    ready_ = true;
    LOGI("Il2CppResolver initialized successfully (libil2cpp.so base=0x%lx)",
         static_cast<unsigned long>(il2cpp_mod.base));
    return true;
}

Il2CppDomain* Il2CppResolver::DomainGet() {
    return p_domain_get ? p_domain_get() : nullptr;
}

Il2CppThread* Il2CppResolver::ThreadAttach(Il2CppDomain* domain) {
    return (p_thread_attach && domain) ? p_thread_attach(domain) : nullptr;
}

void Il2CppResolver::ThreadDetach(Il2CppThread* thread) {
    if (p_thread_detach && thread) p_thread_detach(thread);
}

const Il2CppAssembly** Il2CppResolver::DomainGetAssemblies(Il2CppDomain* domain, size_t* size) {
    return (p_domain_get_assemblies && domain) ? p_domain_get_assemblies(domain, size) : nullptr;
}

const Il2CppImage* Il2CppResolver::AssemblyGetImage(const Il2CppAssembly* assembly) {
    if (p_assembly_get_image && assembly) return p_assembly_get_image(assembly);
    // Fallback: when using libunity.so .bss 0x1ae53f0, assemblies[i] is passed directly
    return reinterpret_cast<const Il2CppImage*>(assembly);
}

const char* Il2CppResolver::ImageGetName(const Il2CppImage* image) {
    return (p_image_get_name && image) ? p_image_get_name(image) : nullptr;
}

size_t Il2CppResolver::ImageGetClassCount(const Il2CppImage* image) {
    return (p_image_get_class_count && image) ? p_image_get_class_count(image) : 0;
}

Il2CppClass* Il2CppResolver::ImageGetClass(const Il2CppImage* image, size_t index) {
    return (p_image_get_class && image) ? p_image_get_class(image, index) : nullptr;
}

Il2CppClass* Il2CppResolver::ClassFromName(const Il2CppImage* image, const char* namespaze, const char* name) {
    return (p_class_from_name && image) ? p_class_from_name(image, namespaze, name) : nullptr;
}

const MethodInfo* Il2CppResolver::ClassGetMethodFromName(Il2CppClass* klass, const char* name, int args_count) {
    if (p_unity_find_method && klass && name) {
        return p_unity_find_method(klass, name, args_count, 0, nullptr);
    }
    return (p_class_get_method_from_name && klass) ? p_class_get_method_from_name(klass, name, args_count) : nullptr;
}

const MethodInfo* Il2CppResolver::ClassGetMethods(Il2CppClass* klass, void** iter) {
    return (p_class_get_methods && klass) ? p_class_get_methods(klass, iter) : nullptr;
}

const char* Il2CppResolver::MethodGetName(const MethodInfo* method) {
    return (p_method_get_name && method) ? p_method_get_name(method) : nullptr;
}

uintptr_t Il2CppResolver::MethodGetPointer(const MethodInfo* method) {
    if (!method) return 0;
    const auto* qwords = reinterpret_cast<const uintptr_t*>(method);
    if (p_unity_find_method) {
        static ModuleInfo il2cpp_mod = FindModule("libil2cpp.so");
        static bool logged = false;
        if (!logged) {
            logged = true;
            LOGI("MethodInfo sample qw=[0x%lx, 0x%lx, 0x%lx, 0x%lx, 0x%lx] il2cpp=[0x%lx..0x%lx]",
                 static_cast<unsigned long>(qwords[0]),
                 static_cast<unsigned long>(qwords[1]),
                 static_cast<unsigned long>(qwords[2]),
                 static_cast<unsigned long>(qwords[3]),
                 static_cast<unsigned long>(qwords[4]),
                 static_cast<unsigned long>(il2cpp_mod.base),
                 static_cast<unsigned long>(il2cpp_mod.base + il2cpp_mod.size));
        }
        if (il2cpp_mod.base && il2cpp_mod.size) {
            for (int k = 0; k < 6; ++k) {
                if (qwords[k] >= il2cpp_mod.base && qwords[k] < il2cpp_mod.base + il2cpp_mod.size) {
                    return qwords[k];
                }
            }
        }
        return qwords[1];
    }
    const auto* stub = reinterpret_cast<const MethodInfoStub*>(method);
    return reinterpret_cast<uintptr_t>(stub->methodPointer);
}

Il2CppString* Il2CppResolver::StringNew(const char* str) {
    if (!str) return nullptr;
    if (p_string_new) return p_string_new(str);
    // Fallback: System.String.FastAllocateString(int length) in mscorlib
    using fn_fast_alloc = Il2CppString* (*)(int32_t);
    static fn_fast_alloc p_fast_alloc = nullptr;
    if (!p_fast_alloc) {
        p_fast_alloc = reinterpret_cast<fn_fast_alloc>(
            FindMethodPointer("System", "String", "FastAllocateString", 1));
    }
    if (!p_fast_alloc) return nullptr;
    size_t len = std::strlen(str);
    Il2CppString* s = p_fast_alloc(static_cast<int32_t>(len));
    if (!s) return nullptr;
    auto* chars = reinterpret_cast<uint16_t*>(reinterpret_cast<uint8_t*>(s) + 0x14);
    for (size_t i = 0; i < len; ++i) {
        chars[i] = static_cast<uint8_t>(str[i]);
    }
    return s;
}

void* Il2CppResolver::ResolveIcall(const char* name) {
    return (p_resolve_icall && name) ? p_resolve_icall(name) : nullptr;
}

const Il2CppImage* Il2CppResolver::FindImage(const char* image_name) {
    auto* domain = DomainGet();
    if (!domain || !image_name) return nullptr;
    size_t count = 0;
    const auto** assemblies = DomainGetAssemblies(domain, &count);
    for (size_t i = 0; i < count; ++i) {
        const auto* img = AssemblyGetImage(assemblies[i]);
        const char* name = ImageGetName(img);
        if (name && std::strcmp(name, image_name) == 0) {
            return img;
        }
    }
    return nullptr;
}

Il2CppClass* Il2CppResolver::FindClass(const char* namespaze, const char* name) {
    if (!name) return nullptr;
    const char* ns = namespaze ? namespaze : "";

    if (p_unity_get_class) {
        static const char* kCandidateImages[] = {
            "mscorlib.dll",
            "mscorlib",
            "UnityEngine.CoreModule",
            "UnityEngine.InputLegacyModule",
            "UnityEngine.InputModule",
            "Unity.InputSystem",
            "Logic.dll",
            "Logic",
            "Assembly-CSharp",
            "Assembly-CSharp.dll",
            "Assembly-CSharp-firstpass",
            "MoleMole",
            "UnityEngine",
        };
        for (const char* img_name : kCandidateImages) {
            if (auto* klass = p_unity_get_class(img_name, ns, name)) {
                return klass;
            }
        }
        return nullptr;
    }

    auto* domain = DomainGet();
    if (!domain) return nullptr;
    size_t count = 0;
    const auto** assemblies = DomainGetAssemblies(domain, &count);
    for (size_t i = 0; i < count; ++i) {
        const auto* img = AssemblyGetImage(assemblies[i]);
        if (!img) continue;
        auto* klass = ClassFromName(img, ns, name);
        if (klass) return klass;
    }
    return nullptr;
}

uintptr_t Il2CppResolver::FindMethodPointer(const char* namespaze, const char* class_name,
                                            const char* method_name, int args_count) {
    auto* klass = FindClass(namespaze, class_name);
    if (!klass) return 0;
    const auto* method = ClassGetMethodFromName(klass, method_name, args_count);
    return MethodGetPointer(method);
}

} // namespace zzz
