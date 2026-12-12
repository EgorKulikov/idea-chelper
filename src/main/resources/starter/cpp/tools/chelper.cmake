# Builds a task and runs it on its tests, or writes its submission, or runs the tasks that are kept
# as tests: what the IDE does, and what can be done by hand.
#
#     cmake -DTASK=<task> [-DACTION=run|build|submission] [-DCONFIG=Release|Debug] [-DCONFIGURE=<arguments>]
#           -P tools/chelper.cmake
#     cmake -DACTION=tests [-DCONFIG=Release|Debug] [-DCONFIGURE=<arguments>] -P tools/chelper.cmake
#
# "build" only builds the task, for a debugger to start. The project is built in build/<config>, configured the first time with the CONFIGURE arguments
# (for instance -G "MinGW Makefiles", or -DCMAKE_CXX_COMPILER=clang++). What the tester is asked
# for goes through the environment, see tools/tester.cpp.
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
# built: what is run from here on is not in the way of another build
file(LOCK "${BUILD}" DIRECTORY RELEASE)

if(ACTION STREQUAL "run")
    if(CMAKE_HOST_WIN32)
        set(TESTER "${BUILD}/bin/chelper_tester.exe")
    else()
        set(TESTER "${BUILD}/bin/chelper_tester")
    endif()
    # the tests say how it went: a failed one is not a failure of this script
    execute_process(COMMAND "${TESTER}" "${BUILD}/bin" "${CHELPER_TASKS}/${TASK}")
elseif(ACTION STREQUAL "tests")
    execute_process(
        COMMAND "${CMAKE_CTEST_COMMAND}" -C "${CONFIG}" --output-on-failure
        WORKING_DIRECTORY "${BUILD}"
        RESULT_VARIABLE RESULT)
    if(NOT RESULT EQUAL 0)
        message(FATAL_ERROR "Some of the tests failed")
    endif()
endif()
