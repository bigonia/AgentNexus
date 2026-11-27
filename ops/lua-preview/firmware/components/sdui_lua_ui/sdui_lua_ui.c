#include "sdui_lua_ui.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
#include <ctype.h>
#include "lua.h"
#include "lauxlib.h"
#include "lualib.h"
#include "board_support.h"
#include "esp_log.h"
#include "esp_heap_caps.h"
#include "mem_probe.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"

#define SCRIPT_PATH "/sdcard/ui/main.lua"
#define MEMORY_LIMIT (256U * 1024U)
#define SOURCE_LIMIT (64U * 1024U)
#define OBJECT_LIMIT 48
#define INSTRUCTION_LIMIT 100000
static const char *TAG = "LUA_UI";
static lua_State *s_lua;
typedef struct { size_t bytes, peak; unsigned budget_failures; mem_owner_t owner; } lua_memory_t;
static lua_memory_t s_memory = {.owner = MEM_OWNER_LUA_RUNTIME};

static void log_lua_memory(const char *stage, const lua_memory_t *memory)
{
    ESP_LOGI(TAG, "[LUA_MEM][%s] requested_current=%u requested_peak=%u limit=%u budget_failures=%u task=%s stack_min_free=%u",
             stage, (unsigned)memory->bytes, (unsigned)memory->peak, (unsigned)MEMORY_LIMIT,
             memory->budget_failures, pcTaskGetName(NULL), (unsigned)uxTaskGetStackHighWaterMark(NULL));
}
static bool s_loaded;
static bool s_disabled;
static int s_module;
static const lv_font_t *s_fonts[3];
static lv_obj_t *s_root;
static lv_obj_t *s_objects[OBJECT_LIMIT];
static int s_count;


#define TYPE_LIMIT 8
#define FIELD_LIMIT 16
#define MANIFEST_PREFIX "--[=[SDUI_SECTION_V1\n"
typedef struct {
    char name[32], kind[8];
    bool required;
    unsigned max_bytes;
    double minimum, maximum;
    bool has_min, has_max;
} section_field_t;
typedef struct {
    char type[64], title[65], error[129];
    section_field_t fields[FIELD_LIMIT];
    int count;
    bool ready;
} section_t;
static section_t *s_sections;
static char s_module_error[129];
static int s_section_count;
static int s_section_capacity;
static size_t s_text_bytes;
static bool s_animated[OBJECT_LIMIT];
static int s_animation_count;

static bool bounded_string(const cJSON *v, size_t max, bool empty)
{
    return cJSON_IsString(v) && (empty || v->valuestring[0]) && strlen(v->valuestring) <= max;
}

static bool identifier(const char *s)
{
    if (!s || !((*s >= 'A' && *s <= 'Z') || (*s >= 'a' && *s <= 'z') || *s == '_')) return false;
    for (++s; *s; ++s) {
        if (!((*s >= 'A' && *s <= 'Z') || (*s >= 'a' && *s <= 'z') ||
              (*s >= '0' && *s <= '9') || *s == '_')) return false;
    }
    return true;
}

static bool allowed_keys(const cJSON *obj, const char *const *keys)
{
    const cJSON *v, *other;
    if (!cJSON_IsObject(obj)) return false;
    cJSON_ArrayForEach(v, obj) {
        bool found = false;
        for (int i = 0; keys[i]; ++i) if (!strcmp(v->string, keys[i])) found = true;
        if (!found) return false;
        for (other = v->next; other; other = other->next)
            if (!strcmp(v->string, other->string)) return false;
    }
    return true;
}

static bool decode_manifest(const cJSON *manifest, section_t *out, int *count)
{
    const char *const top_keys[] = {"extension_api", "sections", NULL};
    const char *const section_keys[] = {"type", "title", "fields", NULL};
    const char *const field_keys[] = {"name", "kind", "required", "min", "max", "max_bytes", NULL};
    const cJSON *api = cJSON_GetObjectItemCaseSensitive(manifest, "extension_api");
    const cJSON *sections = cJSON_GetObjectItemCaseSensitive(manifest, "sections");
    if (!allowed_keys(manifest, top_keys) || !cJSON_IsNumber(api) || api->valuedouble != 1 ||
        !cJSON_IsArray(sections) || cJSON_GetArraySize(sections) < 1 || cJSON_GetArraySize(sections) > TYPE_LIMIT) return false;
    *count = 0;
    const cJSON *item;
    cJSON_ArrayForEach(item, sections) {
        section_t *entry = &out[*count];
        memset(entry, 0, sizeof(*entry));
        const cJSON *type = cJSON_GetObjectItemCaseSensitive(item, "type");
        const cJSON *title = cJSON_GetObjectItemCaseSensitive(item, "title");
        const cJSON *fields = cJSON_GetObjectItemCaseSensitive(item, "fields");
        if (!allowed_keys(item, section_keys) || !bounded_string(type, 63, false) ||
            strncmp(type->valuestring, "custom.", 7) || !identifier(type->valuestring + 7) ||
            !bounded_string(title, 64, false) || !cJSON_IsArray(fields) || cJSON_GetArraySize(fields) > FIELD_LIMIT) return false;
        for (int i = 0; i < *count; ++i) if (!strcmp(out[i].type, type->valuestring)) return false;
        strcpy(entry->type, type->valuestring); strcpy(entry->title, title->valuestring);
        strcpy(entry->error, "not_loaded");
        const cJSON *field;
        cJSON_ArrayForEach(field, fields) {
            section_field_t *f = &entry->fields[entry->count];
            const cJSON *name = cJSON_GetObjectItemCaseSensitive(field, "name");
            const cJSON *kind = cJSON_GetObjectItemCaseSensitive(field, "kind");
            const cJSON *required = cJSON_GetObjectItemCaseSensitive(field, "required");
            const cJSON *min = cJSON_GetObjectItemCaseSensitive(field, "min");
            const cJSON *max = cJSON_GetObjectItemCaseSensitive(field, "max");
            const cJSON *bytes = cJSON_GetObjectItemCaseSensitive(field, "max_bytes");
            if (!allowed_keys(field, field_keys) || !bounded_string(name, 31, false) || !identifier(name->valuestring) ||
                !strcmp(name->valuestring, "type") || !strcmp(name->valuestring, "scene_id") ||
                !bounded_string(kind, 7, false) || (required && !cJSON_IsBool(required))) return false;
            for (int i = 0; i < entry->count; ++i) if (!strcmp(entry->fields[i].name, name->valuestring)) return false;
            strcpy(f->name, name->valuestring); strcpy(f->kind, kind->valuestring); f->required = cJSON_IsTrue(required);
            bool numeric = !strcmp(f->kind, "number") || !strcmp(f->kind, "integer");
            if (!strcmp(f->kind, "string")) {
                if (!cJSON_IsNumber(bytes) || bytes->valuedouble < 1 || bytes->valuedouble > 512 ||
                    bytes->valuedouble != floor(bytes->valuedouble) || min || max) return false;
                f->max_bytes = (unsigned)bytes->valuedouble;
            } else if (numeric) {
                if (bytes || (min && (!cJSON_IsNumber(min) || !isfinite(min->valuedouble))) ||
                    (max && (!cJSON_IsNumber(max) || !isfinite(max->valuedouble)))) return false;
                f->has_min = min != NULL; f->has_max = max != NULL;
                f->minimum = min ? min->valuedouble : 0; f->maximum = max ? max->valuedouble : 0;
                if (min && max && f->minimum > f->maximum) return false;
            } else if (strcmp(f->kind, "boolean") || min || max || bytes) return false;
            entry->count++;
        }
        (*count)++;
    }
    return true;
}

esp_err_t sdui_lua_ui_parse_manifest(const char *source, size_t length, cJSON **manifest)
{
    *manifest = NULL;
    size_t prefix = strlen(MANIFEST_PREFIX) - 1;
    if (!source || length <= prefix + 1 || length > SOURCE_LIMIT || memcmp(source, MANIFEST_PREFIX, prefix) || memchr(source, 0, length)) return ESP_ERR_INVALID_ARG;
    if (source[prefix] == '\r') ++prefix;
    if (source[prefix++] != '\n') return ESP_ERR_INVALID_ARG;
    size_t end = prefix;
    while (end + 4 <= length && end - prefix <= 8192 && memcmp(source + end, "]=]", 3)) ++end;
    if (end + 4 > length || end - prefix > 8192 || (source[end + 3] != '\n' && !(end + 5 <= length && source[end + 3] == '\r' && source[end + 4] == '\n'))) return ESP_ERR_INVALID_ARG;
    const char *parse_end = NULL;
    int depth = 0;
    bool quoted = false, escaped = false;
    for (size_t i = prefix; i < end; ++i) {
        unsigned char c = (unsigned char)source[i];
        if (i + 6 <= end && !memcmp(source + i, "\\u0000", 6)) return ESP_ERR_INVALID_ARG;
        if (quoted) {
            if (escaped) escaped = false;
            else if (c == '\\') escaped = true;
            else if (c == '"') quoted = false;
        } else if (c == '"') quoted = true;
        else if (c == '{' || c == '[') { if (++depth > 5) return ESP_ERR_INVALID_ARG; }
        else if (c == '}' || c == ']') { if (--depth < 0) return ESP_ERR_INVALID_ARG; }
    }
    if (quoted || depth) return ESP_ERR_INVALID_ARG;
    cJSON *root = cJSON_ParseWithLengthOpts(source + prefix, end - prefix, &parse_end, false);
    if (!root) return ESP_ERR_INVALID_ARG;
    while (parse_end < source + end && isspace((unsigned char)*parse_end)) ++parse_end;
    section_t *scratch = heap_caps_calloc(TYPE_LIMIT, sizeof(section_t), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    int count;
    if (!scratch) { cJSON_Delete(root); return ESP_ERR_NO_MEM; }
    bool valid = parse_end == source + end && decode_manifest(root, scratch, &count);
    heap_caps_free(scratch);
    if (!valid) { cJSON_Delete(root); return ESP_ERR_INVALID_ARG; }
    *manifest = root;
    return ESP_OK;
}

void sdui_lua_ui_set_manifest(const cJSON *manifest)
{
    s_section_count = 0;
    if (!manifest) return;
    const cJSON *sections = cJSON_GetObjectItemCaseSensitive(manifest, "sections");
    int count = cJSON_GetArraySize(sections);
    if (!cJSON_IsArray(sections) || count < 1 || count > TYPE_LIMIT) { sdui_lua_ui_fail("invalid_manifest"); return; }
    if (count > s_section_capacity) {
        section_t *registry = mem_probe_realloc(MEM_OWNER_LUA_RUNTIME, s_sections,
                                               (size_t)count * sizeof(section_t), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
        if (!registry) { sdui_lua_ui_fail("registry_memory"); return; }
        s_sections = registry;
        s_section_capacity = count;
    }
    if (!decode_manifest(manifest, s_sections, &s_section_count)) {
        s_section_count = 0;
        sdui_lua_ui_fail("invalid_manifest");
    }
}

void sdui_lua_ui_fail(const char *error)
{
    s_disabled = true;
    snprintf(s_module_error, sizeof(s_module_error), "%s", error);
    for (int i = 0; i < s_section_count; ++i) {
        s_sections[i].ready = false;
        snprintf(s_sections[i].error, sizeof(s_sections[i].error), "%s", error);
    }
}

const char *sdui_lua_ui_error(void)
{
    return s_module_error;
}

cJSON *sdui_lua_ui_sections(void)
{
    cJSON *array = cJSON_CreateArray();
    if (!array) return NULL;
    for (int i = 0; i < s_section_count; ++i) {
        section_t *entry = &s_sections[i];
        cJSON *item = cJSON_CreateObject(), *fields = cJSON_CreateArray();
        if (!item || !fields) { cJSON_Delete(item); cJSON_Delete(fields); goto fail; }
        if (!cJSON_AddItemToArray(array, item)) { cJSON_Delete(item); cJSON_Delete(fields); goto fail; }
        if (!cJSON_AddItemToObject(item, "fields", fields)) { cJSON_Delete(fields); goto fail; }
        if (!cJSON_AddStringToObject(item, "type", entry->type) || !cJSON_AddStringToObject(item, "title", entry->title) ||
            !cJSON_AddStringToObject(item, "state", entry->ready ? "ready" : "failed") ||
            !cJSON_AddStringToObject(item, "error", entry->error)) goto fail;
        for (int j = 0; j < entry->count; ++j) {
            section_field_t *f = &entry->fields[j];
            cJSON *v = cJSON_CreateObject();
            if (!v) goto fail;
            if (!cJSON_AddItemToArray(fields, v)) { cJSON_Delete(v); goto fail; }
            if (!cJSON_AddStringToObject(v, "name", f->name) || !cJSON_AddStringToObject(v, "kind", f->kind) ||
                !cJSON_AddBoolToObject(v, "required", f->required) ||
                (f->max_bytes && !cJSON_AddNumberToObject(v, "max_bytes", f->max_bytes)) ||
                (f->has_min && !cJSON_AddNumberToObject(v, "min", f->minimum)) ||
                (f->has_max && !cJSON_AddNumberToObject(v, "max", f->maximum))) goto fail;
        }
    }
    return array;
fail:
    cJSON_Delete(array); return NULL;
}

const char *sdui_lua_ui_check(const cJSON *body)
{
    const cJSON *type = cJSON_GetObjectItemCaseSensitive(body, "type");
    if (!cJSON_IsString(type)) return "invalid_request";
    section_t *entry = NULL;
    for (int i = 0; i < s_section_count; ++i) if (!strcmp(s_sections[i].type, type->valuestring)) entry = &s_sections[i];
    if (!entry) return "unsupported_request";
    if (!entry->ready) return "not_ready";
    size_t text_bytes = 0;
    const cJSON *v, *other;
    cJSON_ArrayForEach(v, body) {
        for (other = v->next; other; other = other->next) if (!strcmp(v->string, other->string)) return "invalid_request";
        if (!strcmp(v->string, "type") || !strcmp(v->string, "scene_id")) continue;
        section_field_t *f = NULL;
        for (int i = 0; i < entry->count; ++i) if (!strcmp(entry->fields[i].name, v->string)) f = &entry->fields[i];
        if (!f) return "invalid_request";
        if (!strcmp(f->kind, "string")) {
            if (!bounded_string(v, f->max_bytes, true)) return "invalid_request";
            text_bytes += strlen(v->valuestring);
            if (text_bytes > 2048) return "invalid_request";
        } else if (!strcmp(f->kind, "boolean")) {
            if (!cJSON_IsBool(v)) return "invalid_request";
        } else if (!cJSON_IsNumber(v) || !isfinite(v->valuedouble) ||
                   (!strcmp(f->kind, "integer") && floor(v->valuedouble) != v->valuedouble) ||
                   (f->has_min && v->valuedouble < f->minimum) || (f->has_max && v->valuedouble > f->maximum)) return "invalid_request";
    }
    for (int i = 0; i < entry->count; ++i)
        if (entry->fields[i].required && !cJSON_GetObjectItemCaseSensitive(body, entry->fields[i].name)) return "invalid_request";
    return NULL;
}

static void *limited_alloc(void *ud, void *ptr, size_t old_size, size_t new_size)
{
    lua_memory_t *memory = ud;
    if (!ptr) old_size = 0;
    if (!new_size) {
        mem_probe_free(memory->owner, ptr);
        memory->bytes -= old_size;
        return NULL;
    }
    if (new_size > MEMORY_LIMIT || memory->bytes - old_size > MEMORY_LIMIT - new_size) {
        memory->budget_failures++;
        return NULL;
    }
    void *result = mem_probe_realloc(memory->owner, ptr, new_size, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (result) {
        memory->bytes = memory->bytes - old_size + new_size;
        if (memory->bytes > memory->peak) memory->peak = memory->bytes;
    }
    return result;
}

static void instruction_hook(lua_State *state, lua_Debug *debug)
{
    (void)debug;
    luaL_error(state, "UI callback instruction budget exceeded");
}

static int checked_int(lua_State *state, int index, int low, int high)
{
    lua_Integer value = luaL_checkinteger(state, index);
    luaL_argcheck(state, value >= low && value <= high, index, "out of range");
    return (int)value;
}

static lv_obj_t *get_object(lua_State *state)
{
    int id = checked_int(state, 1, 1, s_count);
    return s_objects[id - 1];
}

static void geometry(lua_State *state, int first, int *x, int *y, int *w, int *h)
{
    if (!s_root) luaL_error(state, "drawing is only allowed during render");
    int width = lv_obj_get_width(s_root), height = lv_obj_get_height(s_root);
    *x = checked_int(state, first, 0, width - 1);
    *y = checked_int(state, first + 1, 0, height - 1);
    *w = checked_int(state, first + 2, 1, width - *x);
    *h = checked_int(state, first + 3, 1, height - *y);
    if (s_count >= OBJECT_LIMIT) luaL_error(state, "UI object budget exceeded");
}

/* ui.label(x,y,w,h,text,color,font): font=1 body, 2 title, 3 accent. */
static int make_label(lua_State *state)
{
    int x,y,w,h;
    geometry(state, 1, &x,&y,&w,&h);
    size_t length;
    const char *text = luaL_checklstring(state, 5, &length);
    luaL_argcheck(state, length <= 512 && strlen(text) == length, 5, "invalid text length");
    if (length > 4096 - s_text_bytes) return luaL_error(state, "text budget exceeded");
    s_text_bytes += length;
    int color = checked_int(state, 6, 0, 0xffffff);
    int font = checked_int(state, 7, 1, 3);
    lv_obj_t *obj = lv_label_create(s_root);
    if (!obj) return luaL_error(state, "LVGL label allocation failed");
    s_objects[s_count++] = obj;
    lv_obj_set_pos(obj, x, y);
    lv_obj_set_size(obj, w, h);
    lv_obj_set_style_text_font(obj, s_fonts[font - 1], 0);
    lv_obj_set_style_text_color(obj, lv_color_hex(color), 0);
    lv_label_set_text(obj, text);
    lv_label_set_long_mode(obj, LV_LABEL_LONG_WRAP);
    lua_pushinteger(state, s_count);
    return 1;
}

/* ui.box(x,y,w,h,color,radius). */
static int make_box(lua_State *state)
{
    int x,y,w,h;
    geometry(state, 1, &x,&y,&w,&h);
    int color = checked_int(state, 5, 0, 0xffffff);
    int radius = checked_int(state, 6, 0, 512);
    lv_obj_t *obj = lv_obj_create(s_root);
    if (!obj) return luaL_error(state, "LVGL object allocation failed");
    s_objects[s_count++] = obj;
    lv_obj_remove_style_all(obj);
    lv_obj_set_pos(obj, x, y);
    lv_obj_set_size(obj, w, h);
    lv_obj_set_style_bg_color(obj, lv_color_hex(color), 0);
    lv_obj_set_style_bg_opa(obj, LV_OPA_COVER, 0);
    lv_obj_set_style_radius(obj, radius, 0);
    lv_obj_remove_flag(obj, LV_OBJ_FLAG_SCROLLABLE | LV_OBJ_FLAG_CLICKABLE);
    lua_pushinteger(state, s_count);
    return 1;
}

static int background(lua_State *state)
{
    if (!s_root) return luaL_error(state, "drawing is only allowed during render");
    int color = checked_int(state, 1, 0, 0xffffff);
    lv_obj_set_style_bg_color(s_root, lv_color_hex(color), 0);
    return 0;
}

static void animate_opa(void *obj, int32_t value)
{
    lv_obj_set_style_opa(obj, (lv_opa_t)value, 0);
}

/* One bounded native pulse per object; no Lua per-frame callback. */
static int pulse(lua_State *state)
{
    lv_obj_t *obj = get_object(state);
    int index = (int)lua_tointeger(state, 1) - 1;
    if (!s_animated[index]) {
        if (s_animation_count >= 8) return luaL_error(state, "animation budget exceeded");
        s_animated[index] = true; s_animation_count++;
    }
    int low = checked_int(state, 2, 0, 255);
    int high = checked_int(state, 3, low, 255);
    int duration = checked_int(state, 4, 100, 60000);
    lv_anim_delete(obj, animate_opa);
    lv_anim_t animation;
    lv_anim_init(&animation);
    lv_anim_set_var(&animation, obj);
    lv_anim_set_exec_cb(&animation, animate_opa);
    lv_anim_set_values(&animation, low, high);
    lv_anim_set_duration(&animation, duration);
    lv_anim_set_reverse_duration(&animation, duration);
    lv_anim_set_repeat_count(&animation, LV_ANIM_REPEAT_INFINITE);
    if (!lv_anim_start(&animation)) return luaL_error(state, "animation allocation failed");
    return 0;
}

static int dimensions(lua_State *state)
{
    if (!s_root) return luaL_error(state, "size is only available during render");
    lua_pushinteger(state, lv_obj_get_width(s_root));
    lua_pushinteger(state, lv_obj_get_height(s_root));
    return 2;
}

/* Runs inside pcall so allocation errors during library setup are protected. */
static int preview_randomseed(lua_State *state) { return luaL_error(state, "preview_randomseed_unsupported"); }
static int preview_pulse(lua_State *state) { return luaL_error(state, "preview_animation_unsupported"); }

static int load_module(lua_State *state)
{
    luaL_requiref(state, "_G", luaopen_base, 1); lua_pop(state, 1);
    luaL_requiref(state, "math", luaopen_math, 1);
    lua_getfield(state, -1, "randomseed"); lua_pushinteger(state, 20261126); lua_call(state, 1, 0);
    lua_pushcfunction(state, preview_randomseed); lua_setfield(state, -2, "randomseed"); lua_pop(state, 1);
    luaL_requiref(state, "string", luaopen_string, 1); lua_pop(state, 1);
    luaL_requiref(state, "table", luaopen_table, 1); lua_pop(state, 1);
    const char *blocked[] = {"dofile", "loadfile", "load", "collectgarbage", "print",
        "pcall", "xpcall", "setmetatable", "getmetatable", NULL};
    for (int i = 0; blocked[i]; ++i) { lua_pushnil(state); lua_setglobal(state, blocked[i]); }
    const luaL_Reg functions[] = {{"label",make_label},{"box",make_box},
        {"background",background},{"pulse",preview_pulse},{"size",dimensions},{NULL,NULL}};
    luaL_newlib(state, functions);
    lua_setglobal(state, "ui");
    size_t length = (size_t)lua_tointeger(state, 2);
    const char *source = lua_touserdata(state, 1);
    if (luaL_loadbufferx(state, source, length, "@ui/main.lua", "t") != LUA_OK) return lua_error(state);
    lua_call(state, 0, 1);
    luaL_checktype(state, -1, LUA_TTABLE);
    lua_getfield(state, -1, "sections");
    luaL_checktype(state, -1, LUA_TTABLE);
    for (int i = 0; i < s_section_count; ++i) {
        lua_getfield(state, -1, s_sections[i].type);
        s_sections[i].ready = lua_isfunction(state, -1);
        strcpy(s_sections[i].error, s_sections[i].ready ? "" : "missing_entry");
        lua_pop(state, 1);
    }
    lua_pop(state, 1);
    s_module = luaL_ref(state, LUA_REGISTRYINDEX);
    return 0;
}

void sdui_lua_ui_init(const lv_font_t *body, const lv_font_t *title, const lv_font_t *accent)
{
    s_fonts[0] = body; s_fonts[1] = title; s_fonts[2] = accent;
}

void sdui_lua_ui_load_source(const char *source, size_t length)
{
    if (!board_display_lock(-1)) return;
    if (s_loaded) { board_display_unlock(); return; }
    s_loaded = true;
    cJSON *manifest = NULL;
    bool valid = sdui_lua_ui_parse_manifest(source, length, &manifest) == ESP_OK;
    if (valid) {
        sdui_lua_ui_set_manifest(manifest);
        valid = s_section_count > 0 && !s_disabled;
    }
    cJSON_Delete(manifest);
    if (!valid && !s_disabled) sdui_lua_ui_fail("invalid_manifest");
    if (valid) {
        s_lua = lua_newstate(limited_alloc, &s_memory);
        if (s_lua) {
            /* Pass source without unprotected Lua string allocation. */
            lua_pushcfunction(s_lua, load_module);
            lua_pushlightuserdata(s_lua, (void *)source);
            lua_pushinteger(s_lua, length);
        }
    }
    if (!valid || !s_lua) goto done;
    lua_sethook(s_lua, instruction_hook, LUA_MASKCOUNT, INSTRUCTION_LIMIT);
    int result = lua_pcall(s_lua, 2, 0, 0);
    lua_sethook(s_lua, NULL, 0, 0);
    if (result != LUA_OK) {
        ESP_LOGE(TAG, "Script load failed: %s", lua_tostring(s_lua, -1));
        lua_close(s_lua); s_lua = NULL;
        sdui_lua_ui_fail("load_failed");
    } else {
        ESP_LOGI(TAG, "Loaded Lua UI source (Lua heap %u bytes)", (unsigned)s_memory.bytes);
    }
done:
    if (!s_lua && !s_disabled) sdui_lua_ui_fail(valid ? "load_failed" : "invalid_manifest");
    log_lua_memory("load", &s_memory);
    mem_probe_log_modules(TAG);
    board_display_unlock();
}

void sdui_lua_ui_load(void)
{
    FILE *file = fopen(SCRIPT_PATH, "rb");
    if (!file) return;
    char *source = mem_probe_alloc(MEM_OWNER_LUA_SOURCE, SOURCE_LIMIT + 1, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!source) { fclose(file); sdui_lua_ui_load_source(NULL, 0); return; }
    size_t length = fread(source, 1, SOURCE_LIMIT + 1, file);
    bool valid = !ferror(file) && length > 0 && length <= SOURCE_LIMIT;
    fclose(file);
    sdui_lua_ui_load_source(valid ? source : NULL, length);
    mem_probe_free(MEM_OWNER_LUA_SOURCE, source);
}

esp_err_t sdui_lua_ui_validate(const char *source, size_t length)
{
    if (!source || !length || length > SOURCE_LIMIT) return ESP_ERR_INVALID_ARG;
    lua_memory_t memory = {.owner = MEM_OWNER_LUA_VALIDATE};
    lua_State *state = lua_newstate(limited_alloc, &memory);
    if (!state) { log_lua_memory("validate_create_failed", &memory); return ESP_ERR_NO_MEM; }
    /* luaL_loadbufferx protects compilation errors; do not execute uploaded code. */
    int result = luaL_loadbufferx(state, source, length, "@sd-ui", "t");
    log_lua_memory("validate", &memory);
    lua_close(state);
    mem_probe_log_modules(TAG);
    return result == LUA_OK ? ESP_OK : result == LUA_ERRMEM ? ESP_ERR_NO_MEM : ESP_ERR_INVALID_ARG;
}

const char *sdui_lua_ui_state(void)
{
    if (s_disabled) return "failed";
    if (s_lua) return "loaded";
    return s_loaded ? "failed" : "native";
}

static void push_json(lua_State *state, const cJSON *value, int depth)
{
    if (depth > 8) luaL_error(state, "data nesting limit exceeded");
    if (cJSON_IsString(value)) lua_pushstring(state, value->valuestring);
    else if (cJSON_IsNumber(value)) lua_pushnumber(state, value->valuedouble);
    else if (cJSON_IsBool(value)) lua_pushboolean(state, cJSON_IsTrue(value));
    else if (cJSON_IsArray(value) || cJSON_IsObject(value)) {
        lua_newtable(state);
        int i = 1;
        const cJSON *child;
        cJSON_ArrayForEach(child, value) {
            push_json(state, child, depth + 1);
            if (cJSON_IsArray(value)) lua_rawseti(state, -2, i++);
            else lua_setfield(state, -2, child->string);
        }
    } else lua_pushnil(state);
}

static int render_callback(lua_State *state)
{
    const cJSON *body = lua_touserdata(state, 1);
    lua_gc(state, LUA_GCCOLLECT);
    lua_rawgeti(state, LUA_REGISTRYINDEX, s_module);
    lua_getfield(state, -1, "sections");
    lua_getfield(state, -1, cJSON_GetObjectItemCaseSensitive(body, "type")->valuestring);
    luaL_checktype(state, -1, LUA_TFUNCTION);
    push_json(state, body, 0);
    lua_call(state, 1, 1);
    return 1;
}

static void root_deleted(lv_event_t *event)
{
    if (lv_event_get_target(event) == s_root) {
        s_root = NULL;
        s_count = 0;
    }
}

esp_err_t sdui_lua_ui_render(const cJSON *body)
{
    if (!board_display_lock(-1)) return ESP_ERR_TIMEOUT;
    esp_err_t status = ESP_FAIL;
    if (!s_lua || s_disabled) goto done;
    lv_obj_t *screen = lv_screen_active();
    if (s_root) lv_obj_delete(s_root);
    s_root = lv_obj_create(screen);
    if (!s_root) {
        ESP_LOGE(TAG, "Lua root allocation failed; native fallback for this boot");
        s_disabled = true;
        lua_close(s_lua); s_lua = NULL;
        goto done;
    }
    lv_obj_remove_style_all(s_root);
    lv_obj_set_size(s_root, lv_display_get_horizontal_resolution(NULL), lv_display_get_vertical_resolution(NULL));
    lv_obj_set_style_bg_color(s_root, lv_color_black(), 0);
    lv_obj_set_style_bg_opa(s_root, LV_OPA_COVER, 0);
    lv_obj_remove_flag(s_root, LV_OBJ_FLAG_SCROLLABLE | LV_OBJ_FLAG_CLICKABLE);
    lv_obj_add_event_cb(s_root, root_deleted, LV_EVENT_DELETE, NULL);
    lv_obj_update_layout(s_root);
    s_count = 0; s_text_bytes = 0; s_animation_count = 0;
    memset(s_animated, 0, sizeof(s_animated));
    lua_pushcfunction(s_lua, render_callback);
    lua_pushlightuserdata(s_lua, (void *)body);
    lua_sethook(s_lua, instruction_hook, LUA_MASKCOUNT, INSTRUCTION_LIMIT);
    int result = lua_pcall(s_lua, 1, 1, 0);
    lua_sethook(s_lua, NULL, 0, 0);
    bool accepted = result == LUA_OK && lua_isboolean(s_lua, -1) && lua_toboolean(s_lua, -1) && s_count > 0;
    if (result != LUA_OK) {
        ESP_LOGE(TAG, "Render failed; native fallback for this boot: %s", lua_tostring(s_lua, -1));
        s_disabled = true;
    }
    lua_settop(s_lua, 0);
    if (!accepted) { lv_obj_delete(s_root); s_disabled = true; }
    else status = ESP_OK;
    if (s_disabled) { lua_close(s_lua); s_lua = NULL; sdui_lua_ui_fail("render_failed"); }
    log_lua_memory("render", &s_memory);
done:
    if (status != ESP_OK && !s_lua) sdui_lua_ui_fail("render_failed");
    board_display_unlock();
    return status;
}
