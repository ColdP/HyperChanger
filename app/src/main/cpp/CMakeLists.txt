cmake_minimum_required(VERSION 3.22.1)
project(HyperChangerDock LANGUAGES CXX ASM)
add_library(hyperchanger_dock SHARED
    dock_entry.cpp
    targets/home/dock_native_hooks.cpp
    targets/home/dock_native_motion.cpp
    targets/home/dock_native_motion_arm64.S)
target_include_directories(hyperchanger_dock PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_features(hyperchanger_dock PRIVATE cxx_std_20)
target_compile_options(hyperchanger_dock PRIVATE -Wall -Wextra -Werror -fvisibility=hidden)
target_link_options(hyperchanger_dock PRIVATE -Wl,-z,max-page-size=16384)
target_link_libraries(hyperchanger_dock PRIVATE android binder_ndk log dl)

add_library(hyperchanger_folder SHARED
    folder_entry.cpp
    targets/home/home_compatibility_probe.cpp
    targets/home/dock_native_reveal.cpp
    targets/home/dock_reveal_capture_arm64.S
    targets/home/widgets/widget_capabilities.cpp
    targets/home/widgets/widget_support_arm64.S
    targets/home/folder_spacing.cpp
    targets/home/folder_spacing_arm64.S
    targets/home/folder_blur_arm64.S
    targets/home/home_appearance_arm64.S
    targets/home/shortcut_nomask_arm64.S
    targets/home/home_launch_tilt.cpp)
target_include_directories(hyperchanger_folder PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_features(hyperchanger_folder PRIVATE cxx_std_20)
target_compile_options(hyperchanger_folder PRIVATE -Wall -Wextra -Werror -fvisibility=hidden)
# The runtime observer and compatibility probe share inline AOT scanners.
# Keep debug symbols, but avoid unoptimized loops over millions of words.
set_source_files_properties(targets/home/folder_spacing.cpp targets/home/home_compatibility_probe.cpp
    PROPERTIES COMPILE_OPTIONS "$<$<CONFIG:Debug>:-O2>")
target_link_options(hyperchanger_folder PRIVATE -Wl,-z,max-page-size=16384)
target_link_libraries(hyperchanger_folder PRIVATE android log dl)

add_library(hyperchanger_gallery SHARED
    gallery_entry.cpp
    targets/gallery/gallery_font_hook.cpp
    targets/gallery/gallery_photo_info.cpp
    targets/gallery/gallery_hooks.cpp
    targets/gallery/gallery_hooks_arm64.S)
target_include_directories(hyperchanger_gallery PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_features(hyperchanger_gallery PRIVATE cxx_std_20)
target_compile_options(hyperchanger_gallery PRIVATE -Wall -Wextra -Werror -fvisibility=hidden)
target_link_options(hyperchanger_gallery PRIVATE -Wl,-z,max-page-size=16384)
target_link_libraries(hyperchanger_gallery PRIVATE android log dl)

include(FetchContent)
# Unmodified src/ and COPYING from the HarfBuzz 12.3.2 upstream tag.
FetchContent_Declare(clock_font_harfbuzz
    URL "${CMAKE_CURRENT_SOURCE_DIR}/third_party/harfbuzz-12.3.2-source.tar.xz"
    URL_HASH SHA256=2304a80ed7b1d348b6d2731229c75e37f927f2e84e7e414a6f7fa3b091e74ba8)
FetchContent_MakeAvailable(clock_font_harfbuzz)
add_library(hyperchanger_clockfont SHARED
    clock_font_subset.cpp
    "${clock_font_harfbuzz_SOURCE_DIR}/src/harfbuzz-subset.cc")
target_include_directories(hyperchanger_clockfont PRIVATE "${clock_font_harfbuzz_SOURCE_DIR}/src")
target_compile_features(hyperchanger_clockfont PRIVATE cxx_std_17)
target_compile_options(hyperchanger_clockfont PRIVATE -fvisibility=hidden -ffunction-sections -fdata-sections)
target_link_options(hyperchanger_clockfont PRIVATE -Wl,-z,max-page-size=16384 -Wl,--gc-sections)
