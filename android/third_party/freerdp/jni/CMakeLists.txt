cmake_minimum_required(VERSION 3.22)
project(waypoint_rdp C)

# DEPS_PREFIX：build.sh 装好的 OpenSSL + FreeRDP 静态库前缀（$WORK/prefix/<abi>）
set(CMAKE_FIND_ROOT_PATH_MODE_PACKAGE BOTH)
list(APPEND CMAKE_PREFIX_PATH "${DEPS_PREFIX}")
list(APPEND CMAKE_FIND_ROOT_PATH "${DEPS_PREFIX}")
set(OPENSSL_ROOT_DIR "${DEPS_PREFIX}")
set(OPENSSL_USE_STATIC_LIBS ON)

find_package(WinPR REQUIRED CONFIG PATHS "${DEPS_PREFIX}/lib/cmake/WinPR3" NO_DEFAULT_PATH)
find_package(FreeRDP REQUIRED CONFIG PATHS "${DEPS_PREFIX}/lib/cmake/FreeRDP3" NO_DEFAULT_PATH)
find_package(FreeRDP-Client REQUIRED CONFIG PATHS "${DEPS_PREFIX}/lib/cmake/FreeRDP-Client3" NO_DEFAULT_PATH)

add_library(waypoint-rdp SHARED waypoint_rdp.c)
target_compile_options(waypoint-rdp PRIVATE -Os -ffunction-sections -fdata-sections -Wall)
target_link_libraries(waypoint-rdp PRIVATE freerdp-client freerdp winpr android jnigraphics log)
# 只导出 JNI 入口（JNI_OnLoad 来自 WinPR）；其余符号由版本脚本全部隐藏，配合 --gc-sections 去掉没用到的 FreeRDP/OpenSSL 代码
target_link_options(waypoint-rdp PRIVATE
  -Wl,--gc-sections -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/exports.map
  -Wl,-z,max-page-size=16384)
