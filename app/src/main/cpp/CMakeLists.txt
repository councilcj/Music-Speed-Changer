cmake_minimum_required(VERSION 3.22.1)
project(studio CXX)
set(CMAKE_CXX_STANDARD 17)
add_library(studio SHARED jni.cpp)
target_compile_options(studio PRIVATE -O3)
# An executable named lib*.so in the library output folder is packaged by Gradle and extracted on install.
add_executable(libroothelper.so roothelper.cpp)
set_target_properties(libroothelper.so PROPERTIES RUNTIME_OUTPUT_DIRECTORY ${CMAKE_LIBRARY_OUTPUT_DIRECTORY})
target_compile_options(libroothelper.so PRIVATE -O2)
