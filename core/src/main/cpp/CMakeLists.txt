cmake_minimum_required(VERSION 3.22)
project(xlab CXX)
add_library(xlab SHARED xlab.cpp)
# always at full speed: an unoptimized build of this is many times slower
target_compile_options(xlab PRIVATE -std=c++17 -O3 -ffast-math -Wall)
