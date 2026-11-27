# Upstream Lua 5.4.8, MIT license in README. No interpreter/compiler executables.
file(GLOB lua_sources "src/*.c")
list(REMOVE_ITEM lua_sources "${CMAKE_CURRENT_SOURCE_DIR}/src/lua.c" "${CMAKE_CURRENT_SOURCE_DIR}/src/luac.c")
idf_component_register(SRCS ${lua_sources} INCLUDE_DIRS "src")
# Bound nested parser/C calls for MCU task stacks (upstream default is 200).
target_compile_definitions(${COMPONENT_LIB} PRIVATE LUAI_MAXCCALLS=32)
