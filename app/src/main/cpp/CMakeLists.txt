cmake_minimum_required(VERSION 3.22.1)
project("localai_native")

add_library(
    localai_native
    SHARED
    native-lib.cpp
)

find_library(
    log-lib
    log
)

target_link_libraries(
    localai_native
    ${log-lib}
)
