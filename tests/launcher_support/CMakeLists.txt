# Headless unit tests of the launcher support (port/launcher_support.cpp, port/save_import.cpp) and check of the
# settings in recomplauncher.json: no ROM, no window.
# One command: cmake --build <build> --target run_launcher_support_tests
if (NOT CMAKE_CROSSCOMPILING AND NOT WIN32)
    add_executable(launcher_support_tests EXCLUDE_FROM_ALL
        test_launcher_support.cpp
        test_save_import.cpp
        ${CMAKE_SOURCE_DIR}/port/launcher_support.cpp
        ${CMAKE_SOURCE_DIR}/port/save_import.cpp
    )
    target_include_directories(launcher_support_tests PRIVATE ${CMAKE_SOURCE_DIR}/port)
    set_target_properties(launcher_support_tests PROPERTIES CXX_STANDARD 20 CXX_STANDARD_REQUIRED ON)

    add_custom_target(run_launcher_support_tests
        COMMAND launcher_support_tests
        COMMAND ${Python3_EXECUTABLE} ${CMAKE_CURRENT_SOURCE_DIR}/check_manifest_settings.py ${CMAKE_SOURCE_DIR}
        DEPENDS launcher_support_tests
        COMMENT "Running the launcher support unit tests"
    )
endif()
