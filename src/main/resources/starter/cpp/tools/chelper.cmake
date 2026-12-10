# Builds a task and runs it on its tests, or writes its submission: what the IDE does for a task,
# and what can be done by hand.
#
#     cmake -DTASK=<task> [-DACTION=run|submission] [-DCONFIG=Release|Debug] [-DCONFIGURE=<arguments>]
#           [-DTASKS=<directory of the tasks>] -P tools/chelper.cmake
#
# The project is built in build/<config>, configured the first time with the CONFIGURE arguments
# (for instance -G "MinGW Makefiles", or -DCMAKE_CXX_COMPILER=clang++). What the tester is asked
# for goes through the environment, see tools/tester.cpp.
get_filename_component(ROOT "${CMAKE_CURRENT_LIST_DIR}/.." ABSOLUTE)
if(NOT TASK)
    message(FATAL_ERROR "Which task? -DTASK=<task>")
endif()
if(NOT ACTION)
    set(ACTION run)
endif()
if(NOT CONFIG)
    set(CONFIG Release)
endif()
if(NOT TASKS)
    set(TASKS tasks)
endif()
string(TOLOWER "${CONFIG}" DIRECTORY)
set(BUILD "${ROOT}/build/${DIRECTORY}")

# configured the first time, and again when a task or a part of one has come or gone
file(GLOB SOURCES "${ROOT}/${TASKS}/*/*.cpp")
if(NOT EXISTS "${BUILD}/CMakeCache.txt")
    set(CONFIGURED "")
    separate_arguments(CONFIGURE_ARGUMENTS NATIVE_COMMAND "${CONFIGURE}")
elseif(EXISTS "${BUILD}/chelper_sources.txt")
    file(READ "${BUILD}/chelper_sources.txt" CONFIGURED)
    set(CONFIGURE_ARGUMENTS "")
endif()
if(NOT "${CONFIGURED}" STREQUAL "${SOURCES}")
    execute_process(
        COMMAND "${CMAKE_COMMAND}" -S "${ROOT}" -B "${BUILD}" "-DCMAKE_BUILD_TYPE=${CONFIG}" ${CONFIGURE_ARGUMENTS}
        RESULT_VARIABLE RESULT)
    if(NOT RESULT EQUAL 0)
        message(FATAL_ERROR "The project could not be configured")
    endif()
    file(WRITE "${BUILD}/chelper_sources.txt" "${SOURCES}")
endif()

if(ACTION STREQUAL "submission")
    set(TARGET "${TASK}_submission")
else()
    set(TARGET "${TASK}_all")
endif()
execute_process(
    COMMAND "${CMAKE_COMMAND}" --build "${BUILD}" --config "${CONFIG}" --target "${TARGET}" --parallel
    RESULT_VARIABLE RESULT)
if(NOT RESULT EQUAL 0)
    message(FATAL_ERROR "${TASK} could not be built")
endif()

if(ACTION STREQUAL "run")
    if(CMAKE_HOST_WIN32)
        set(TESTER "${BUILD}/bin/chelper_tester.exe")
    else()
        set(TESTER "${BUILD}/bin/chelper_tester")
    endif()
    # the tests say how it went: a failed one is not a failure of this script
    execute_process(COMMAND "${TESTER}" "${BUILD}/bin" "${ROOT}/${TASKS}/${TASK}")
endif()
