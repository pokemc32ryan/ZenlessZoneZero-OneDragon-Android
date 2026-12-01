#pragma once

#include <cstddef>
#include <cstdint>

namespace zzz {

struct ModuleInfo {
    uintptr_t base = 0;
    size_t size = 0;
};

// Finds the base address and mapped size of a loaded shared library from /proc/self/maps.
ModuleInfo FindModule(const char* soname);

// Resolves an exported dynamic symbol from a loaded ELF64 module in memory (bypasses linker namespaces).
void* FindModuleSymbol(const char* soname_substr, const char* symbol_name);

// Changes page protection to RWX, writes bytes, and flushes instruction cache.
bool WriteMemory(uintptr_t addr, const void* data, size_t size);

// Writes a single 32-bit ARM64 instruction safely.
bool WriteInstruction(uintptr_t addr, uint32_t insn);

// Decodes an IL2CPP internal-call wrapper on ARM64 to find the writable function pointer
// slot in .bss/.data that holds the Unity engine native function pointer.
void** FindUnityInternalFunctionPointer(uintptr_t wrapper_addr);

// Scans an ARM64 function body for a BL instruction targeting `target_addr` and returns
// the address of that BL instruction (or 0 if not found).
uintptr_t FindBranchLinkCall(uintptr_t func_start, size_t max_bytes, uintptr_t target_addr);

} // namespace zzz
