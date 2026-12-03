cmake_minimum_required(VERSION 3.22.1)
project(zzz_desktop_mode LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(zzz_desktop_mode SHARED
    zzz_native_bridge.cpp
    memory_utils.cpp
    il2cpp_resolver.cpp
    zzz_input_engine.cpp
    onedragon_server.cpp
)

find_library(log-lib log)

target_link_libraries(zzz_desktop_mode
    ${log-lib}
    dl
)

add_library(uinput_gamepad SHARED
    uinput_gamepad.cpp
)
