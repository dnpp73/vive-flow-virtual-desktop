cmake_minimum_required(VERSION 3.22.1)
project(viveflowdesktop_host_tests LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_EXPORT_COMPILE_COMMANDS ON)

option(ENABLE_SANITIZERS "Enable AddressSanitizer and UndefinedBehaviorSanitizer" ON)

set(JNI_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/..")

add_library(vfd_pure_core STATIC
    "${JNI_ROOT}/core/frame_pacer.cpp"
    "${JNI_ROOT}/input/desktop_workspace.cpp"
    "${JNI_ROOT}/input/controller_logic.cpp"
)

target_include_directories(vfd_pure_core PUBLIC "${JNI_ROOT}")

set(STRICT_FLAGS -Wall -Wextra -Wpedantic -Werror)
target_compile_options(vfd_pure_core PUBLIC ${STRICT_FLAGS})

if(ENABLE_SANITIZERS)
    target_compile_options(vfd_pure_core PUBLIC -fsanitize=address,undefined -fno-omit-frame-pointer)
    target_link_options(vfd_pure_core PUBLIC -fsanitize=address,undefined)
endif()

enable_testing()

function(add_vfd_test target_name source_file)
    add_executable(${target_name} ${source_file})
    target_link_libraries(${target_name} PRIVATE vfd_pure_core)
    add_test(NAME ${target_name} COMMAND ${target_name})
endfunction()

add_vfd_test(test_desktop_workspace test_desktop_workspace.cpp)
add_vfd_test(test_frame_pacer test_frame_pacer.cpp)
add_vfd_test(test_controller_logic test_controller_logic.cpp)
add_vfd_test(test_shared_state test_shared_state.cpp)
