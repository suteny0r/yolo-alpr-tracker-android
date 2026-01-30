cmake_minimum_required(VERSION 3.22.1)

project("alpr_tracker")

# Set C++ standard
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Optimization flags for release builds
set(CMAKE_CXX_FLAGS_RELEASE "${CMAKE_CXX_FLAGS_RELEASE} -O3 -ffast-math -DNDEBUG")

# NCNN library path - download from https://github.com/Tencent/ncnn/releases
# Extract to app/src/main/cpp/ncnn-android-vulkan/
set(NCNN_DIR ${CMAKE_SOURCE_DIR}/ncnn-android-vulkan/${ANDROID_ABI})

# Check if NCNN exists
if(EXISTS "${NCNN_DIR}/lib/libncnn.a")
    message(STATUS "Found NCNN at: ${NCNN_DIR}")
else()
    message(WARNING "NCNN not found at ${NCNN_DIR}")
    message(WARNING "Download from: https://github.com/Tencent/ncnn/releases")
    message(WARNING "Extract ncnn-YYYYMMDD-android-vulkan.zip to app/src/main/cpp/ncnn-android-vulkan/")
endif()

# Include NCNN headers
include_directories(${NCNN_DIR}/include/ncnn)

# Set NCNN library path directly (static library)
set(NCNN_LIBRARY ${NCNN_DIR}/lib/libncnn.a)

# Vulkan/glslang libraries (required for NCNN Vulkan build)
set(GLSLANG_LIBS
    ${NCNN_DIR}/lib/libglslang.a
    ${NCNN_DIR}/lib/libSPIRV.a
    ${NCNN_DIR}/lib/libOSDependent.a
    ${NCNN_DIR}/lib/libGenericCodeGen.a
    ${NCNN_DIR}/lib/libMachineIndependent.a
    ${NCNN_DIR}/lib/libglslang-default-resource-limits.a
)

# Verify NCNN exists
if(NOT EXISTS ${NCNN_LIBRARY})
    message(FATAL_ERROR "NCNN library not found at ${NCNN_LIBRARY}")
endif()

# OpenMP - NCNN was built with OpenMP, so we must link it statically
# Use -fopenmp and -static-openmp to link libomp.a statically into our .so
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -fopenmp")
set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} -static-openmp")

# Android NDK libraries
find_library(log-lib log)
find_library(android-lib android)
find_library(jnigraphics-lib jnigraphics)

# Vulkan for GPU acceleration (optional but recommended for Adreno)
find_library(vulkan-lib vulkan)

# Source files
set(SOURCES
    alpr_jni.cpp
    yolo_detector.cpp
    byte_tracker.cpp
    kalman_filter.cpp
)

# Create shared library
add_library(alpr_tracker SHARED ${SOURCES})

# Link libraries
target_link_libraries(alpr_tracker
    ${NCNN_LIBRARY}
    ${GLSLANG_LIBS}
    ${log-lib}
    ${android-lib}
    ${jnigraphics-lib}
    ${vulkan-lib}
)

# Include directories
target_include_directories(alpr_tracker PRIVATE
    ${CMAKE_SOURCE_DIR}
    ${NCNN_DIR}/include
)
