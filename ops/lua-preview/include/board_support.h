#pragma once
#include <stdbool.h>
static inline bool board_display_lock(int wait) { (void)wait; return true; }
static inline void board_display_unlock(void) {}
