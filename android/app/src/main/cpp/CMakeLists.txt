cmake_minimum_required(VERSION 3.22.1)
project(melodixnode CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(melodixnode SHARED node_bridge.cpp)

# 16 KB page alignment for Android 15+ devices.
target_link_options(melodixnode PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(melodixnode PRIVATE log dl)
