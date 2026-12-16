# A project of competitive programming tasks. Every directory of the tasks directory with a main.cpp
# is a task: its solution, built as the program <task>, with the optional parts next to it, each a
# program of its own: checker.cpp, interactor.cpp, run_twice.cpp (the interactor of a task whose
# solution is run several times), stress.cpp and extra_tests.cpp (they print tests) and brute.cpp
# (a slow solution that is right).
#
#     <task>             the solution
#     <task>_submission  writes the single file to submit and compiles it, to see that it can be
#     <task>_all         the solution, its parts, the file to submit and the tester: what
#                        tools/chelper.cmake builds to run a task
#
# A task archived "with tests" is kept, with its tests, in the tests directory: there it goes on
# being built, as test.<task>, and is a test of the project (ctest), which is how a change of the
# library that breaks an old solution is seen. A kept task is a directory with a task.json: one
# that has a main.cpp and no task.json is not one, and is neither built nor run.
#
# Where the directories are is what chelper.properties says, see tools/settings.cmake.
#
# This file belongs to the project: the compiler flags, the standard and the rest are yours to change.
cmake_minimum_required(VERSION 3.16)
project(tasks CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
if(NOT CMAKE_BUILD_TYPE AND NOT CMAKE_CONFIGURATION_TYPES)
    set(CMAKE_BUILD_TYPE Release)
endif()

# What a solution does not use of the library is left out of its submission: the functions, types,
# variables and macros of the included files that nothing names. OFF puts the files in whole.
option(CHELPER_REMOVE_UNUSED "Leave what a solution does not use out of its submission" ON)

# every program in one directory, whatever the generator
set(CMAKE_RUNTIME_OUTPUT_DIRECTORY ${CMAKE_BINARY_DIR}/bin)
foreach(CONFIGURATION DEBUG RELEASE RELWITHDEBINFO MINSIZEREL)
    set(CMAKE_RUNTIME_OUTPUT_DIRECTORY_${CONFIGURATION} ${CMAKE_BINARY_DIR}/bin)
endforeach()

set(CHELPER_ROOT ${CMAKE_SOURCE_DIR})
include(tools/settings.cmake)
# where the library is
set(CHELPER_LIBRARY ${CMAKE_SOURCE_DIR}/library)
set(CHELPER_PARTS "^(checker|interactor|run_twice|stress|extra_tests|brute)$")

add_executable(chelper_tester tools/tester.cpp)
add_executable(chelper_inliner tools/inliner.cpp)
find_package(Threads)
if(Threads_FOUND)
    target_link_libraries(chelper_tester PRIVATE Threads::Threads)
endif()
if(CHELPER_REMOVE_UNUSED)
    set(CHELPER_INLINER_OPTIONS)
else()
    set(CHELPER_INLINER_OPTIONS --keep-unused)
endif()

# With Visual C++ a program that aborts says so in a window and waits: tools/quiet.cpp has it say so to
# the standard error and end.
function(chelper_quiet PROGRAM)
    if(MSVC AND EXISTS ${CMAKE_SOURCE_DIR}/tools/quiet.cpp)
        target_sources(${PROGRAM} PRIVATE ${CMAKE_SOURCE_DIR}/tools/quiet.cpp)
    endif()
endfunction()

# Where a program can be copied as it runs (fork), tools/serve.cpp has a stress run start the programs
# of a task once and ask each for one test after another, instead of starting them for every test.
# It is linked into them, and the tester is told that it is.
if(NOT WIN32 AND EXISTS ${CMAKE_SOURCE_DIR}/tools/serve.cpp)
    add_library(chelper_serve OBJECT tools/serve.cpp)
    target_compile_definitions(chelper_tester PRIVATE CHELPER_SERVES)
endif()
# It is the first file a program is linked of: what is in it takes over before anything of the
# program itself is run, see tools/serve.cpp. Given as an option of the link, which comes before the
# files of the program in the command; among its sources it would come after them.
function(chelper_serve PROGRAM)
    if(TARGET chelper_serve)
        add_dependencies(${PROGRAM} chelper_serve)
        target_link_options(${PROGRAM} PRIVATE $<TARGET_OBJECTS:chelper_serve>)
        set_property(TARGET ${PROGRAM} APPEND PROPERTY LINK_DEPENDS $<TARGET_OBJECTS:chelper_serve>)
    endif()
endfunction()

# The programs of the task in DIRECTORY, called PROGRAM and PROGRAM_<part>. The list of the part
# programs is left in CHELPER_PART_TARGETS.
function(chelper_programs PROGRAM DIRECTORY)
    add_executable(${PROGRAM} ${DIRECTORY}/main.cpp)
    # LOCAL is defined when a task is built here, and not on the judge
    target_compile_definitions(${PROGRAM} PRIVATE LOCAL)
    target_include_directories(${PROGRAM} PRIVATE ${CHELPER_LIBRARY})
    chelper_quiet(${PROGRAM})
    chelper_serve(${PROGRAM})
    set(PART_TARGETS)
    file(GLOB PARTS ${DIRECTORY}/*.cpp)
    foreach(SOURCE ${PARTS})
        get_filename_component(PART ${SOURCE} NAME_WE)
        if(PART MATCHES "${CHELPER_PARTS}")
            add_executable(${PROGRAM}_${PART} ${SOURCE})
            target_include_directories(${PROGRAM}_${PART} PRIVATE ${CHELPER_LIBRARY})
            chelper_quiet(${PROGRAM}_${PART})
            chelper_serve(${PROGRAM}_${PART})
            list(APPEND PART_TARGETS ${PROGRAM}_${PART})
        endif()
    endforeach()
    set(CHELPER_PART_TARGETS ${PART_TARGETS} PARENT_SCOPE)
endfunction()

# looked at again by every build: a new task or a new part needs nothing else
file(GLOB CHELPER_SOURCES CONFIGURE_DEPENDS ${CHELPER_TASKS}/*/*.cpp)
file(GLOB CHELPER_MAINS ${CHELPER_TASKS}/*/main.cpp)
foreach(SOURCE ${CHELPER_MAINS})
    get_filename_component(DIRECTORY ${SOURCE} DIRECTORY)
    get_filename_component(TASK ${DIRECTORY} NAME)
    chelper_programs(${TASK} ${DIRECTORY})

    # The submission is made in the build directory first. Running a task copies it to where it
    # is submitted from as it is; asking for the submission itself also compiles it, without LOCAL,
    # the way the judge will: what was left out of it may have been needed after all.
    set(INLINED ${CMAKE_BINARY_DIR}/submissions/${TASK}/main.cpp)
    add_custom_target(${TASK}_inlined
        COMMAND chelper_inliner ${SOURCE} -o ${INLINED} -I ${CHELPER_LIBRARY} -U LOCAL ${CHELPER_INLINER_OPTIONS}
        COMMAND ${CMAKE_COMMAND} -E copy_if_different ${INLINED} ${CHELPER_SUBMISSION}
        BYPRODUCTS ${INLINED}
        COMMENT "Writing the submission of ${TASK}"
        VERBATIM)
    set_source_files_properties(${INLINED} PROPERTIES GENERATED TRUE)
    add_library(${TASK}_checked OBJECT EXCLUDE_FROM_ALL ${INLINED})
    add_dependencies(${TASK}_checked ${TASK}_inlined)
    add_custom_target(${TASK}_submission DEPENDS ${TASK}_inlined)
    add_dependencies(${TASK}_submission ${TASK}_checked)

    add_custom_target(${TASK}_all DEPENDS ${TASK} chelper_tester ${CHELPER_PART_TARGETS})
    add_dependencies(${TASK}_all ${TASK}_inlined)
endforeach()

# the tasks that are kept as tests
if(CHELPER_TESTS)
    enable_testing()
    file(GLOB CHELPER_TEST_SOURCES CONFIGURE_DEPENDS ${CHELPER_TESTS}/*/*.cpp ${CHELPER_TESTS}/*/task.json)
    file(GLOB CHELPER_TEST_MAINS ${CHELPER_TESTS}/*/main.cpp)
    set(CHELPER_TEST_TARGETS chelper_tester)
    foreach(SOURCE ${CHELPER_TEST_MAINS})
        get_filename_component(DIRECTORY ${SOURCE} DIRECTORY)
        get_filename_component(TASK ${DIRECTORY} NAME)
        if(NOT EXISTS ${DIRECTORY}/task.json)
            # no task: other programs may live there too
            continue()
        endif()
        chelper_programs(test.${TASK} ${DIRECTORY})
        list(APPEND CHELPER_TEST_TARGETS test.${TASK} ${CHELPER_PART_TARGETS})
        add_test(NAME ${TASK}
            COMMAND chelper_tester $<TARGET_FILE_DIR:chelper_tester> ${DIRECTORY} test.${TASK})
        # a task that cannot be run with nobody there to type is skipped, and ctest says that it was
        set_tests_properties(${TASK} PROPERTIES ENVIRONMENT "CHELPER_KEPT=1" SKIP_RETURN_CODE 77)
    endforeach()
    # a directory that has the description of a task and no solution cannot be run: it is not left
    # out, it is a test that was skipped, and ctest says so
    file(GLOB CHELPER_TEST_DESCRIPTIONS ${CHELPER_TESTS}/*/task.json)
    foreach(DESCRIPTION ${CHELPER_TEST_DESCRIPTIONS})
        get_filename_component(DIRECTORY ${DESCRIPTION} DIRECTORY)
        get_filename_component(TASK ${DIRECTORY} NAME)
        if(NOT EXISTS ${DIRECTORY}/main.cpp)
            add_test(NAME ${TASK}
                COMMAND ${CMAKE_COMMAND} -E echo "skipped ${TASK}: it has a task.json, but there is no main.cpp")
            set_tests_properties(${TASK} PROPERTIES SKIP_REGULAR_EXPRESSION "^skipped ")
        endif()
    endforeach()
    # what `cmake -DACTION=tests -P tools/chelper.cmake` builds before it runs the tests
    add_custom_target(chelper_tests DEPENDS ${CHELPER_TEST_TARGETS})
endif()
