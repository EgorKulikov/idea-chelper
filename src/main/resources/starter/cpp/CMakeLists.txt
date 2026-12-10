# A project of competitive programming tasks. Every directory of tasks/ with a main.cpp is a task:
# its solution, built as the program <task>, with the optional parts next to it, each a program of
# its own: checker.cpp, interactor.cpp, stress.cpp (prints a test) and brute.cpp (a slow solution
# that is right).
#
#     <task>             the solution
#     <task>_submission  writes the single file to submit, output/main.cpp
#     <task>_all         all of the above and the tester; what tools/chelper.cmake builds
#
# This file belongs to the project: the compiler flags, the standard and the rest are yours to change.
cmake_minimum_required(VERSION 3.16)
project(tasks CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
if(NOT CMAKE_BUILD_TYPE AND NOT CMAKE_CONFIGURATION_TYPES)
    set(CMAKE_BUILD_TYPE Release)
endif()

# every program in one directory, whatever the generator
set(CMAKE_RUNTIME_OUTPUT_DIRECTORY ${CMAKE_BINARY_DIR}/bin)
foreach(CONFIGURATION DEBUG RELEASE RELWITHDEBINFO MINSIZEREL)
    set(CMAKE_RUNTIME_OUTPUT_DIRECTORY_${CONFIGURATION} ${CMAKE_BINARY_DIR}/bin)
endforeach()

# where the library is, and where the submission goes
set(CHELPER_LIBRARY ${CMAKE_SOURCE_DIR}/library)
set(CHELPER_SUBMISSION ${CMAKE_SOURCE_DIR}/output/main.cpp)

add_executable(chelper_tester tools/tester.cpp)
add_executable(chelper_inliner tools/inliner.cpp)
find_package(Threads)
if(Threads_FOUND)
    target_link_libraries(chelper_tester PRIVATE Threads::Threads)
endif()

# looked at again by every build: a new task or a new part needs nothing else
file(GLOB CHELPER_SOURCES CONFIGURE_DEPENDS ${CMAKE_SOURCE_DIR}/tasks/*/*.cpp)
foreach(SOURCE ${CHELPER_SOURCES})
    get_filename_component(PART ${SOURCE} NAME_WE)
    get_filename_component(DIRECTORY ${SOURCE} DIRECTORY)
    get_filename_component(TASK ${DIRECTORY} NAME)
    if(NOT EXISTS ${DIRECTORY}/main.cpp)
        continue()
    endif()
    if(PART STREQUAL "main")
        add_executable(${TASK} ${SOURCE})
        # LOCAL is defined when a task is built here, and not on the judge
        target_compile_definitions(${TASK} PRIVATE LOCAL)
        target_include_directories(${TASK} PRIVATE ${CHELPER_LIBRARY})
        add_custom_target(${TASK}_submission
            COMMAND chelper_inliner ${SOURCE} -o ${CHELPER_SUBMISSION} -I ${CHELPER_LIBRARY} -U LOCAL
            COMMENT "Writing the submission of ${TASK}"
            VERBATIM)
        add_custom_target(${TASK}_all DEPENDS ${TASK} chelper_tester)
        add_dependencies(${TASK}_all ${TASK}_submission)
    elseif(PART MATCHES "^(checker|interactor|stress|brute)$")
        add_executable(${TASK}_${PART} ${SOURCE})
        target_include_directories(${TASK}_${PART} PRIVATE ${CHELPER_LIBRARY})
    endif()
endforeach()
# the parts are of the task: built with it
foreach(SOURCE ${CHELPER_SOURCES})
    get_filename_component(PART ${SOURCE} NAME_WE)
    get_filename_component(DIRECTORY ${SOURCE} DIRECTORY)
    get_filename_component(TASK ${DIRECTORY} NAME)
    if(TARGET ${TASK}_${PART} AND TARGET ${TASK}_all)
        add_dependencies(${TASK}_all ${TASK}_${PART})
    endif()
endforeach()
