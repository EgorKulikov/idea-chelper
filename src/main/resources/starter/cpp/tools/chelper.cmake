# Builds a task and runs it on its tests, or writes its submission, or runs the tasks that are kept
# as tests: what the IDE does, and what can be done by hand.
#
#     cmake -DTASK=<task> [-DACTION=run|build|submission] [-DCONFIG=Release|Debug] [-DCONFIGURE=<arguments>]
#           -P tools/chelper.cmake
#     cmake -DACTION=tests [-DCONFIG=Release|Debug] [-DCONFIGURE=<arguments>] -P tools/chelper.cmake
#
# "build" only builds the task, for a debugger to start. The project is built in build/<config>, configured the first time with the CONFIGURE arguments
# (for instance -G "MinGW Makefiles", or -DCMAKE_CXX_COMPILER=clang++). What the tester is asked
# for goes through the environment, see tools/tester.cpp. The script ends with an error if a test
# failed, or if the tester did not get to run them: with what the tester ended with, where CMake can
# (3.29 and later), with 1 otherwise. CHELPER_SUBMISSION of the environment names a file that the
# "submission" action writes the submission to as well as to the one of the project.
#
# One of these at a time configures and builds in a build/<config>: the script holds a lock on the
# directory while it does (build/<config>/cmake.lock), and another one started meanwhile, for
# another task, from a terminal or for a debugger, waits for it, ten minutes at most. The lock is
# let go before the tests are run: tasks run side by side.
get_filename_component(CHELPER_ROOT "${CMAKE_CURRENT_LIST_DIR}/.." ABSOLUTE)
include("${CMAKE_CURRENT_LIST_DIR}/settings.cmake")
if(NOT ACTION)
    set(ACTION run)
endif()
if(NOT TASK AND NOT ACTION STREQUAL "tests")
    message(FATAL_ERROR "Which task? -DTASK=<task>")
endif()
if(NOT CONFIG)
    set(CONFIG Release)
endif()
string(TOLOWER "${CONFIG}" DIRECTORY)
set(BUILD "${CHELPER_ROOT}/build/${DIRECTORY}")

# configured the first time, and again when a task or a part of one has come or gone
file(GLOB SOURCES "${CHELPER_TASKS}/*/*.cpp")
if(CHELPER_TESTS)
    file(GLOB TEST_SOURCES "${CHELPER_TESTS}/*/*.cpp" "${CHELPER_TESTS}/*/task.json")
    list(APPEND SOURCES "tests:" ${TEST_SOURCES})
endif()
file(MAKE_DIRECTORY "${BUILD}")
file(LOCK "${BUILD}" DIRECTORY GUARD PROCESS TIMEOUT 600 RESULT_VARIABLE LOCKED)
if(NOT LOCKED EQUAL 0)
    message(FATAL_ERROR "${BUILD} is being built by another run that does not end (${LOCKED})")
endif()
set(CONFIGURED "")
set(CONFIGURE_ARGUMENTS "")
if(NOT EXISTS "${BUILD}/CMakeCache.txt")
    separate_arguments(CONFIGURE_ARGUMENTS NATIVE_COMMAND "${CONFIGURE}")
elseif(EXISTS "${BUILD}/chelper_sources.txt")
    file(READ "${BUILD}/chelper_sources.txt" CONFIGURED)
endif()
if(NOT "${CONFIGURED}" STREQUAL "${SOURCES}" OR NOT EXISTS "${BUILD}/chelper_sources.txt")
    execute_process(
        COMMAND "${CMAKE_COMMAND}" -S "${CHELPER_ROOT}" -B "${BUILD}" "-DCMAKE_BUILD_TYPE=${CONFIG}" ${CONFIGURE_ARGUMENTS}
        RESULT_VARIABLE RESULT)
    if(NOT RESULT EQUAL 0)
        message(FATAL_ERROR "The project could not be configured")
    endif()
    file(WRITE "${BUILD}/chelper_sources.txt" "${SOURCES}")
endif()

if(ACTION STREQUAL "tests")
    if(NOT CHELPER_TESTS)
        message(FATAL_ERROR "The project keeps no tasks as tests: enableUnitTests and testDirectory of chelper.properties say where")
    endif()
    set(TARGET chelper_tests)
elseif(ACTION STREQUAL "submission")
    set(TARGET "${TASK}_submission")
else()
    set(TARGET "${TASK}_all")
endif()
execute_process(
    COMMAND "${CMAKE_COMMAND}" --build "${BUILD}" --config "${CONFIG}" --target "${TARGET}" --parallel
    RESULT_VARIABLE RESULT)
if(NOT RESULT EQUAL 0)
    if(ACTION STREQUAL "tests")
        message(FATAL_ERROR "The tests could not be built")
    endif()
    if(ACTION STREQUAL "submission")
        message(FATAL_ERROR "The submission of ${TASK} could not be made, or does not compile. If something that "
            "was left out of it is needed after all, the file of the library it is in takes the line // chelper: keep")
    endif()
    message(FATAL_ERROR "${TASK} could not be built")
endif()
# CHELPER_SUBMISSION of the environment: a file that gets this submission as well as the one of the
# project, which every task writes; a path that is not absolute is from the root of the project
if(ACTION STREQUAL "submission" AND NOT "$ENV{CHELPER_SUBMISSION}" STREQUAL "")
    get_filename_component(SUBMISSION "$ENV{CHELPER_SUBMISSION}" ABSOLUTE BASE_DIR "${CHELPER_ROOT}")
    get_filename_component(SUBMISSION_DIRECTORY "${SUBMISSION}" DIRECTORY)
    file(MAKE_DIRECTORY "${SUBMISSION_DIRECTORY}")
    execute_process(
        COMMAND "${CMAKE_COMMAND}" -E copy "${BUILD}/submissions/${TASK}/main.cpp" "${SUBMISSION}"
        RESULT_VARIABLE RESULT)
    if(NOT RESULT EQUAL 0)
        message(FATAL_ERROR "The submission of ${TASK} could not be written to ${SUBMISSION}")
    endif()
endif()
# built: what is run from here on is not in the way of another build
file(LOCK "${BUILD}" DIRECTORY RELEASE)

if(ACTION STREQUAL "run")
    if(CMAKE_HOST_WIN32)
        set(TESTER "${BUILD}/bin/chelper_tester.exe")
    else()
        set(TESTER "${BUILD}/bin/chelper_tester")
    endif()
    # The tests say how it went, and so does the script: it ends as the tester does, with 1 if a
    # test failed, and with an error too if the tester did not get to say (it could not be started,
    # or was ended)
    execute_process(COMMAND "${TESTER}" "${BUILD}/bin" "${CHELPER_TASKS}/${TASK}" RESULT_VARIABLE RESULT)
    if(NOT RESULT EQUAL 0)
        if(NOT RESULT EQUAL 1)
            message(STATUS "The tester of ${TASK} ended with ${RESULT}")
        endif()
        if(NOT RESULT MATCHES "^[0-9]+$" OR RESULT GREATER 255)
            set(RESULT 1)
        endif()
        if(CMAKE_VERSION VERSION_LESS 3.29)
            # no other way for a script to end with an error
            message(FATAL_ERROR "Some of the tests of ${TASK} failed")
        endif()
        cmake_language(EXIT ${RESULT})
    endif()
elseif(ACTION STREQUAL "tests")
    execute_process(
        COMMAND "${CMAKE_CTEST_COMMAND}" -C "${CONFIG}" --output-on-failure
        WORKING_DIRECTORY "${BUILD}"
        RESULT_VARIABLE RESULT)
    if(NOT RESULT EQUAL 0)
        message(FATAL_ERROR "Some of the tests failed")
    endif()
endif()
