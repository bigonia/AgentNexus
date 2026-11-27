#pragma once
#include "lvgl.h"
#include "cJSON.h"
#include "esp_err.h"

/* init before SD recovery; load once after mount. Rendering takes the board lock. */
void sdui_lua_ui_init(const lv_font_t *body, const lv_font_t *title, const lv_font_t *accent);
void sdui_lua_ui_load(void);
void sdui_lua_ui_load_source(const char *source, size_t length);
esp_err_t sdui_lua_ui_validate(const char *source, size_t length);
/* Caller holds board display lock. */
const char *sdui_lua_ui_state(void);
/* Render a validated custom section; never overlays built-in types. */
esp_err_t sdui_lua_ui_render(const cJSON *body);
esp_err_t sdui_lua_ui_parse_manifest(const char *source, size_t length, cJSON **manifest);
void sdui_lua_ui_set_manifest(const cJSON *manifest);
cJSON *sdui_lua_ui_sections(void); /* Caller holds board lock; owns result. */
const char *sdui_lua_ui_check(const cJSON *body);
void sdui_lua_ui_fail(const char *error);

const char *sdui_lua_ui_error(void); /* Caller holds board display lock. */
