cmake_minimum_required(VERSION 3.18)
project(qccamjni C)

add_library(qccamjni SHARED qccamjni.c)

# 链接 log 与 dl（dlopen 需要）
find_library(log-lib log)
find_library(dl-lib dl)

target_link_libraries(qccamjni ${log-lib} ${dl-lib})

# C99，避免老编译器报错
set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -std=c99 -Wall -Wextra -Wno-unused-parameter")
