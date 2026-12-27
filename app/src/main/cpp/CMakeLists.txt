cmake_minimum_required(VERSION 3.22.1)
project(revocal_ai LANGUAGES CXX)

add_library(revocal_ai SHARED
    uvr_jni.cpp
    formant_pitch_jni.cpp
)

target_include_directories(revocal_ai PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/vendor
)

# Signalsmith is DSP-heavy; keep it optimized even in debug builds.
set_source_files_properties(formant_pitch_jni.cpp PROPERTIES COMPILE_OPTIONS "-O2")

target_compile_features(revocal_ai PRIVATE cxx_std_17)
target_compile_options(revocal_ai PRIVATE -Wall -Wextra -Werror=return-type -fexceptions)

find_library(log-lib log)
find_library(dl-lib dl)

target_link_libraries(revocal_ai PRIVATE ${log-lib} ${dl-lib})
