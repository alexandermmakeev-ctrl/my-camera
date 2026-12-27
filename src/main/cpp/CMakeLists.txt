cmake_minimum_required(VERSION 3.22.1)
project(camera_ai)

set(MNN_BUILD_DIFFUSION ON CACHE BOOL "" FORCE)
set(MNN_BUILD_LLM ON CACHE BOOL "" FORCE)
set(MNN_BUILD_LLM_OMNI OFF CACHE BOOL "" FORCE)
set(MNN_BUILD_OPENCV ON CACHE BOOL "" FORCE)
set(MNN_IMGCODECS ON CACHE BOOL "" FORCE)
set(MNN_OPENCL ON CACHE BOOL "" FORCE)
set(MNN_BUILD_TEST OFF CACHE BOOL "" FORCE)
set(MNN_BUILD_BENCHMARK OFF CACHE BOOL "" FORCE)
set(MNN_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(MNN_BUILD_DEMO OFF CACHE BOOL "" FORCE)
set(MNN_BUILD_FOR_ANDROID_COMMAND ON CACHE BOOL "" FORCE)
set(MNN_LLM_BUILD_DEMO OFF CACHE BOOL "" FORCE)
set(MNN_LLM_BUILD_TEST OFF CACHE BOOL "" FORCE)
set(BUILD_MLS OFF CACHE BOOL "" FORCE)
set(MNN_BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(MNN_USE_LOGCAT ON CACHE BOOL "" FORCE)
set(MNN_ARM82 ON CACHE BOOL "" FORCE)
set(MNN_LOW_MEMORY ON CACHE BOOL "" FORCE)
set(MNN_SUPPORT_TRANSFORMER_FUSE ON CACHE BOOL "" FORCE)
set(MNN_SEP_BUILD OFF CACHE BOOL "" FORCE)

set(MNN_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../third_party/MNN")
add_subdirectory("${MNN_ROOT}" "${CMAKE_CURRENT_BINARY_DIR}/mnn")

foreach(tool_target
        apply_template
        diffusion_demo
        diffusion_sd35_demo
        sana_diffusion_demo
        wan_diffusion_demo)
    if(TARGET ${tool_target})
        set_target_properties(${tool_target} PROPERTIES EXCLUDE_FROM_ALL TRUE)
    endif()
endforeach()

add_library(camera_ai SHARED ai_jni.cpp)
target_include_directories(camera_ai PRIVATE
        "${MNN_ROOT}/include"
        "${MNN_ROOT}/express"
        "${MNN_ROOT}/source"
        "${MNN_ROOT}/tools"
        "${MNN_ROOT}/schema/current"
        "${MNN_ROOT}/3rd_party"
        "${MNN_ROOT}/3rd_party/flatbuffers/include"
        "${MNN_ROOT}/3rd_party/half"
        "${MNN_ROOT}/3rd_party/imageHelper"
        "${MNN_ROOT}/3rd_party/OpenCLHeaders"
        "${MNN_ROOT}/transformers/llm/engine/include"
        "${MNN_ROOT}/transformers/llm/engine/src"
        "${MNN_ROOT}/transformers/diffusion/engine/include"
        "${MNN_ROOT}/tools/cv/include")
target_link_libraries(camera_ai PRIVATE MNN android log)
target_link_options(camera_ai PRIVATE "-Wl,-z,max-page-size=16384")
