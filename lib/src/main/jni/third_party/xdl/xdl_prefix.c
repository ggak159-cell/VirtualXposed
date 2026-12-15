#include "xdl_prefix.h"

// xdl/Android.mk builds xdl_prefix.c instead of xdl.c directly, giving us direct
// access to xdl_t and internal .symtab/.dynsym helpers without duplicating symbols.
#include "xdl.c"

void *xdl_dsym_prefix(void *handle, const char *prefix, size_t *symbol_size) {
  if (NULL == handle || NULL == prefix) return NULL;
  if (NULL != symbol_size) *symbol_size = 0;

  size_t prefix_len = strlen(prefix);
  if (0 == prefix_len) return NULL;

  xdl_t *self = (xdl_t *)handle;

  // Check .symtab first (mirrors xdl_dsym semantics for ART internal symbols).
  xdl_ensure_symtab_loaded(self);
  if (NULL != self->symtab && NULL != self->strtab) {
    for (size_t i = 0; i < self->symtab_cnt; i++) {
      ElfW(Sym) *sym = self->symtab + i;
      if (!XDL_SYMTAB_IS_EXPORT_SYM(sym->st_shndx)) continue;
      if (sym->st_name >= self->strtab_sz) continue;
      const char *name = self->strtab + sym->st_name;
      if (strncmp(name, prefix, prefix_len) == 0) {
        return xdl_resolve_symbol_address(self, sym, symbol_size);
      }
    }
  }

  // Fallback to .dynsym if present.
  xdl_ensure_dynsym_loaded(self);
  if (NULL != self->dynsym && NULL != self->dynstr) {
    size_t dyn_cnt = 0;
    if (self->sysv_hash.chains_cnt > 0) {
      dyn_cnt = self->sysv_hash.chains_cnt;
    } else if (self->gnu_hash.buckets_cnt > 0 && NULL != self->gnu_hash.chains) {
      for (size_t i = 0; i < self->gnu_hash.buckets_cnt; i++) {
        uint32_t n = self->gnu_hash.buckets[i];
        if (n < self->gnu_hash.symoffset) continue;
        do {
          ElfW(Sym) *sym = self->dynsym + n;
          if (XDL_DYNSYM_IS_EXPORT_SYM(sym->st_shndx) && sym->st_name < self->dynstr_sz) {
            const char *name = self->dynstr + sym->st_name;
            if (strncmp(name, prefix, prefix_len) == 0) {
              return xdl_resolve_symbol_address(self, sym, symbol_size);
            }
          }
        } while ((self->gnu_hash.chains[n++ - self->gnu_hash.symoffset] & 1) == 0);
      }
      return NULL;
    }
    for (size_t i = 0; i < dyn_cnt; i++) {
      ElfW(Sym) *sym = self->dynsym + i;
      if (!XDL_DYNSYM_IS_EXPORT_SYM(sym->st_shndx)) continue;
      if (sym->st_name >= self->dynstr_sz) continue;
      const char *name = self->dynstr + sym->st_name;
      if (strncmp(name, prefix, prefix_len) == 0) {
        return xdl_resolve_symbol_address(self, sym, symbol_size);
      }
    }
  }

  return NULL;
}
