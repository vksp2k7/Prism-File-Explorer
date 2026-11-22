cmake_minimum_required(VERSION 3.18.1)
project(koptjni C)

# JNI bridge to the K2pdfopt engine that KOReader ships as libkoreader-monolibtic.so
# (placed in app/src/main/jniLibs/<abi>/ together with its dependency libluajit.so).
# The bridge itself does not link against them: it dlopen()s them at runtime so that ABIs
# without the KOReader binaries (x86_64) still build and simply report "engine unavailable".
add_library(koptjni SHARED kopt_core.c kopt_jni.c)
set_target_properties(koptjni PROPERTIES C_STANDARD 11)
target_compile_options(koptjni PRIVATE -Wall -O2)
find_library(log-lib log)
target_link_libraries(koptjni ${log-lib} dl)
