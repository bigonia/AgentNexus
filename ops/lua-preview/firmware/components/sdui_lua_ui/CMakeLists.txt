idf_component_register(SRCS "sdui_lua_ui.c" INCLUDE_DIRS "include"
    REQUIRES lua54 lvgl__lvgl json board_support mem_probe freertos)
