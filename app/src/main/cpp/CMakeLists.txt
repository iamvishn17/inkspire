cmake_minimum_required(VERSION 3.22)
project(inkengine CXX)
set(CMAKE_CXX_STANDARD 17)
add_library(inkengine SHARED core.cpp blend.cpp engine.cpp tips.cpp brush.cpp ops.cpp io.cpp renderer.cpp jni.cpp)
# The engine is unusable without optimisation, so debug APKs get it too.
target_compile_options(inkengine PRIVATE -O3 -ffast-math -fno-finite-math-only -Wall -Wextra -fvisibility=hidden)
target_link_libraries(inkengine z GLESv3 jnigraphics log android)
target_link_options(inkengine PRIVATE -Wl,-z,max-page-size=16384)
