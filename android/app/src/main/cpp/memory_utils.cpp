#include "memory_utils.h"

#include <android/log.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <elf.h>
#include <link.h>
#include <sys/mman.h>
#include <unistd.h>

#define LOG_TAG "ZZZDesktopMode"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace zzz {

ModuleInfo FindModule(const char* soname) {
    ModuleInfo info{};
    FILE* fp = std::fopen("/proc/self/maps", "r");
    if (!fp) return info;

    char line[1024];
    uintptr_t min_addr = UINTPTR_MAX;
    uintptr_t max_addr = 0;

    while (std::fgets(line, sizeof(line), fp)) {
        if (!std::strstr(line, soname)) continue;
        uintptr_t start = 0, end = 0;
        if (std::sscanf(line, "%lx-%lx", &start, &end) == 2) {
            if (start < min_addr) min_addr = start;
            if (end > max_addr) max_addr = end;
        }
    }
    std::fclose(fp);

    if (min_addr != UINTPTR_MAX && max_addr > min_addr) {
        info.base = min_addr;
        info.size = max_addr - min_addr;
    }
    return info;
}

void* FindModuleSymbol(const char* soname_substr, const char* symbol_name) {
    struct SearchCtx {
        const char* substr;
        uintptr_t load_bias = 0;
        const Elf64_Phdr* phdrs = nullptr;
        Elf64_Half phnum = 0;
        const char* dlpi_name = nullptr;
    } ctx{soname_substr};

    dl_iterate_phdr([](struct dl_phdr_info* info, size_t /*size*/, void* data) -> int {
        auto* c = static_cast<SearchCtx*>(data);
        if (info->dlpi_name && std::strstr(info->dlpi_name, c->substr)) {
            c->load_bias = static_cast<uintptr_t>(info->dlpi_addr);
            c->phdrs = reinterpret_cast<const Elf64_Phdr*>(info->dlpi_phdr);
            c->phnum = info->dlpi_phnum;
            c->dlpi_name = info->dlpi_name;
            return 1;
        }
        return 0;
    }, &ctx);

    if (!ctx.phdrs || !ctx.load_bias) {
        return nullptr;
    }

    const Elf64_Phdr* dyn_phdr = nullptr;
    for (Elf64_Half i = 0; i < ctx.phnum; ++i) {
        if (ctx.phdrs[i].p_type == PT_DYNAMIC) {
            dyn_phdr = &ctx.phdrs[i];
            break;
        }
    }
    if (!dyn_phdr) return nullptr;

    const auto* dyn = reinterpret_cast<const Elf64_Dyn*>(ctx.load_bias + dyn_phdr->p_vaddr);
    uintptr_t strtab_addr = 0;
    uintptr_t symtab_addr = 0;
    uintptr_t hash_addr = 0;
    uintptr_t gnu_hash_addr = 0;

    auto fix_ptr = [&ctx](uintptr_t val) -> uintptr_t {
        if (val == 0) return 0;
        return (val < ctx.load_bias) ? (ctx.load_bias + val) : val;
    };

    for (; dyn->d_tag != DT_NULL; ++dyn) {
        switch (dyn->d_tag) {
            case DT_STRTAB: strtab_addr = fix_ptr(dyn->d_un.d_ptr); break;
            case DT_SYMTAB: symtab_addr = fix_ptr(dyn->d_un.d_ptr); break;
            case DT_HASH: hash_addr = fix_ptr(dyn->d_un.d_ptr); break;
            case DT_GNU_HASH: gnu_hash_addr = fix_ptr(dyn->d_un.d_ptr); break;
            default: break;
        }
    }
    if (!strtab_addr || !symtab_addr) return nullptr;

    const char* strtab = reinterpret_cast<const char*>(strtab_addr);
    const auto* symtab = reinterpret_cast<const Elf64_Sym*>(symtab_addr);

    if (hash_addr) {
        const auto* hash = reinterpret_cast<const uint32_t*>(hash_addr);
        uint32_t nchain = hash[1];
        for (uint32_t i = 0; i < nchain; ++i) {
            if (symtab[i].st_value == 0) continue;
            const char* name = strtab + symtab[i].st_name;
            if (std::strcmp(name, symbol_name) == 0) {
                return reinterpret_cast<void*>(ctx.load_bias + symtab[i].st_value);
            }
        }
    }

    if (gnu_hash_addr) {
        const auto* gh = reinterpret_cast<const uint32_t*>(gnu_hash_addr);
        uint32_t nbuckets = gh[0];
        uint32_t symoffset = gh[1];
        uint32_t bloom_size = gh[2];
        const auto* buckets = reinterpret_cast<const uint32_t*>(
            gnu_hash_addr + 16 + static_cast<size_t>(bloom_size) * sizeof(uint64_t));
        const auto* chains = buckets + nbuckets;

        uint32_t h = 5381;
        for (const unsigned char* p = reinterpret_cast<const unsigned char*>(symbol_name); *p; ++p) {
            h = (h << 5) + h + *p;
        }

        uint32_t idx = buckets[h % nbuckets];
        if (idx >= symoffset) {
            while (true) {
                const char* name = strtab + symtab[idx].st_name;
                uint32_t chain_val = chains[idx - symoffset];
                if (((chain_val ^ h) & ~1u) == 0 && std::strcmp(name, symbol_name) == 0) {
                    if (symtab[idx].st_value != 0) {
                        return reinterpret_cast<void*>(ctx.load_bias + symtab[idx].st_value);
                    }
                    break;
                }
                if (chain_val & 1u) break;
                ++idx;
            }
        }
    }

    static bool logged_once = false;
    if (!logged_once) {
        logged_once = true;
        LOGE("FindModuleSymbol(%s, %s) failed! dlpi_name=%s bias=0x%lx hash=%p gnu_hash=%p",
             soname_substr, symbol_name, ctx.dlpi_name ? ctx.dlpi_name : "(null)",
             static_cast<unsigned long>(ctx.load_bias),
             reinterpret_cast<void*>(hash_addr), reinterpret_cast<void*>(gnu_hash_addr));
        if (gnu_hash_addr) {
            const auto* gh = reinterpret_cast<const uint32_t*>(gnu_hash_addr);
            uint32_t nbuckets = gh[0];
            uint32_t symoffset = gh[1];
            LOGE("  gnu_hash nbuckets=%u symoffset=%u bloom_size=%u", nbuckets, symoffset, gh[2]);
            int shown = 0;
            for (uint32_t i = symoffset; i < symoffset + 2000; ++i) {
                const char* sname = strtab + symtab[i].st_name;
                if (!sname || !*sname) break;
                if (std::strstr(sname, "il2cpp") || std::strstr(sname, "table") || std::strstr(sname, "Unity")) {
                    LOGE("  matched export[%u] = %s (val=0x%lx)", i, sname,
                         static_cast<unsigned long>(symtab[i].st_value));
                    if (++shown >= 20) break;
                }
            }
            LOGE("  total matched il2cpp/table/Unity exports in first 2000: %d", shown);
        }
    }
    return nullptr;
}

bool WriteMemory(uintptr_t addr, const void* data, size_t size) {
    if (!addr || !data || size == 0) return false;
    long page_size = sysconf(_SC_PAGESIZE);
    if (page_size <= 0) page_size = 4096;

    uintptr_t page_start = addr & ~(static_cast<uintptr_t>(page_size) - 1);
    uintptr_t page_end = (addr + size + page_size - 1) & ~(static_cast<uintptr_t>(page_size) - 1);
    size_t prot_len = page_end - page_start;

    if (mprotect(reinterpret_cast<void*>(page_start), prot_len, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) {
        LOGE("mprotect RWX failed at 0x%lx", static_cast<unsigned long>(addr));
        return false;
    }

    std::memcpy(reinterpret_cast<void*>(addr), data, size);
    __builtin___clear_cache(reinterpret_cast<char*>(addr), reinterpret_cast<char*>(addr + size));
    return true;
}

bool WriteInstruction(uintptr_t addr, uint32_t insn) {
    return WriteMemory(addr, &insn, sizeof(insn));
}

namespace {

int64_t SignExtend(uint64_t val, int bits) {
    uint64_t shift = 64 - bits;
    return static_cast<int64_t>(val << shift) >> shift;
}

// Decode ADRP: [31]=1, [30:29]=immlo, [28:24]=10000, [23:5]=immhi, [4:0]=Rd
bool DecodeAdrp(uint32_t insn, uintptr_t pc, uint8_t& rd, uintptr_t& target) {
    if ((insn & 0x9F000000u) != 0x90000000u) return false;
    rd = static_cast<uint8_t>(insn & 0x1Fu);
    uint64_t immlo = (insn >> 29) & 0x3u;
    uint64_t immhi = (insn >> 5) & 0x7FFFFu;
    int64_t imm = SignExtend((immhi << 2) | immlo, 21) << 12;
    target = static_cast<uintptr_t>(static_cast<int64_t>(pc & ~0xFFFULL) + imm);
    return true;
}

// Decode LDR (unsigned immediate, 64-bit): [31:22]=1111100101, [21:10]=imm12, [9:5]=Rn, [4:0]=Rt
bool DecodeLdrUoff64(uint32_t insn, uint8_t& rn, uint8_t& rt, uint64_t& offset) {
    if ((insn & 0xFFC00000u) != 0xF9400000u) return false;
    rt = static_cast<uint8_t>(insn & 0x1Fu);
    rn = static_cast<uint8_t>((insn >> 5) & 0x1Fu);
    offset = static_cast<uint64_t>((insn >> 10) & 0xFFFu) << 3;
    return true;
}

// Decode ADD (immediate, 64-bit): [31:22]=1001000100, [21:10]=imm12, [9:5]=Rn, [4:0]=Rd
bool DecodeAddImm64(uint32_t insn, uint8_t& rn, uint8_t& rd, uint64_t& imm) {
    if ((insn & 0xFF800000u) != 0x91000000u) return false;
    rd = static_cast<uint8_t>(insn & 0x1Fu);
    rn = static_cast<uint8_t>((insn >> 5) & 0x1Fu);
    imm = static_cast<uint64_t>((insn >> 10) & 0xFFFu);
    if ((insn >> 22) & 1u) imm <<= 12;
    return true;
}

} // namespace

void** FindUnityInternalFunctionPointer(uintptr_t wrapper_addr) {
    if (!wrapper_addr) return nullptr;

    // Track page bases loaded into registers x0..x30 via ADRP (+ optional ADD)
    uintptr_t reg_val[31] = {0};
    bool reg_valid[31] = {false};

    const uint32_t* code = reinterpret_cast<const uint32_t*>(wrapper_addr);
    constexpr size_t kMaxScanInsns = 48;

    for (size_t i = 0; i < kMaxScanInsns; ++i) {
        uint32_t insn = code[i];
        uintptr_t pc = wrapper_addr + i * 4;

        uint8_t rd = 0, rn = 0, rt = 0;
        uintptr_t adrp_page = 0;
        uint64_t imm = 0;

        if (DecodeAdrp(insn, pc, rd, adrp_page) && rd < 31) {
            reg_val[rd] = adrp_page;
            reg_valid[rd] = true;
            continue;
        }
        if (DecodeAddImm64(insn, rn, rd, imm) && rn < 31 && rd < 31 && reg_valid[rn]) {
            reg_val[rd] = reg_val[rn] + imm;
            reg_valid[rd] = true;
            continue;
        }
        if (DecodeLdrUoff64(insn, rn, rt, imm) && rn < 31 && reg_valid[rn]) {
            uintptr_t slot_addr = reg_val[rn] + imm;
            // Look ahead up to 6 instructions to see if rt is branched to (BR/BLR) or checked (CBZ/CBNZ)
            for (size_t j = i + 1; j < i + 7 && j < kMaxScanInsns; ++j) {
                uint32_t next = code[j];
                // BR Xn: 0xD61F0000 | (Xn << 5)
                // BLR Xn: 0xD63F0000 | (Xn << 5)
                bool is_br = (next & 0xFFFFFC1Fu) == 0xD61F0000u && ((next >> 5) & 0x1Fu) == rt;
                bool is_blr = (next & 0xFFFFFC1Fu) == 0xD63F0000u && ((next >> 5) & 0x1Fu) == rt;
                if (is_br || is_blr) {
                    return reinterpret_cast<void**>(slot_addr);
                }
            }
        }
    }
    return nullptr;
}

uintptr_t FindBranchLinkCall(uintptr_t func_start, size_t max_bytes, uintptr_t target_addr) {
    if (!func_start || !target_addr) return 0;
    const uint32_t* code = reinterpret_cast<const uint32_t*>(func_start);
    size_t count = max_bytes / 4;
    for (size_t i = 0; i < count; ++i) {
        uint32_t insn = code[i];
        // BL imm26: [31:26] == 0b100101 (0x94000000)
        if ((insn & 0xFC000000u) == 0x94000000u) {
            uintptr_t pc = func_start + i * 4;
            int64_t offset = SignExtend(insn & 0x03FFFFFFu, 26) << 2;
            uintptr_t dest = static_cast<uintptr_t>(static_cast<int64_t>(pc) + offset);
            if (dest == target_addr) {
                return pc;
            }
        }
    }
    return 0;
}

} // namespace zzz
