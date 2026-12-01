#pragma once

#include <cstddef>
#include <cstdint>

namespace zzz {

struct Il2CppDomain;
struct Il2CppAssembly;
struct Il2CppImage;
struct Il2CppClass;
struct MethodInfo;
struct Il2CppObject;
struct Il2CppString;
struct Il2CppThread;

class Il2CppResolver {
public:
    static bool Initialize();
    static bool IsReady() { return ready_; }

    static Il2CppDomain* DomainGet();
    static Il2CppThread* ThreadAttach(Il2CppDomain* domain);
    static void ThreadDetach(Il2CppThread* thread);

    static const Il2CppAssembly** DomainGetAssemblies(Il2CppDomain* domain, size_t* size);
    static const Il2CppImage* AssemblyGetImage(const Il2CppAssembly* assembly);
    static const char* ImageGetName(const Il2CppImage* image);
    static size_t ImageGetClassCount(const Il2CppImage* image);
    static Il2CppClass* ImageGetClass(const Il2CppImage* image, size_t index);

    static Il2CppClass* ClassFromName(const Il2CppImage* image, const char* namespaze, const char* name);
    static const MethodInfo* ClassGetMethodFromName(Il2CppClass* klass, const char* name, int args_count);
    static const MethodInfo* ClassGetMethods(Il2CppClass* klass, void** iter);
    static const char* MethodGetName(const MethodInfo* method);
    static uintptr_t MethodGetPointer(const MethodInfo* method);

    static Il2CppString* StringNew(const char* str);
    static void* ResolveIcall(const char* name);

    // Helper: searches all loaded assemblies for a class by namespace + name.
    static Il2CppClass* FindClass(const char* namespaze, const char* name);
    // Helper: finds a class in a specific assembly image name (e.g. "UnityEngine.InputModule.dll").
    static const Il2CppImage* FindImage(const char* image_name);
    // Helper: resolves method pointer by class + method name + arg count.
    static uintptr_t FindMethodPointer(const char* namespaze, const char* class_name,
                                       const char* method_name, int args_count);

private:
    static bool ready_;
};

} // namespace zzz
