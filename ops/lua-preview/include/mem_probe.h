#pragma once
#include <stdlib.h>
typedef int mem_owner_t;
#define MEM_OWNER_LUA_RUNTIME 1
#define MEM_OWNER_LUA_SOURCE 2
#define MEM_OWNER_LUA_VALIDATE 3
static inline void *mem_probe_alloc(mem_owner_t o,size_t size,unsigned caps) {(void)o;(void)caps;return malloc(size);}
static inline void *mem_probe_realloc(mem_owner_t o,void *p,size_t size,unsigned caps) {(void)o;(void)caps;return realloc(p,size);}
static inline void mem_probe_free(mem_owner_t o,void *p) {(void)o;free(p);}
static inline void mem_probe_log_modules(const char *tag) {(void)tag;}
