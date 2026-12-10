# What chelper.properties of the project says about where things are; the IDE writes that file.
#
#     CHELPER_TASKS       the directory of the tasks                      (defaultDirectory)
#     CHELPER_SUBMISSION  the single file to submit                       (outputFile)
#     CHELPER_TESTS       the directory of the tasks that are kept as     (testDirectory, when
#                         tests of the library, or nothing                enableUnitTests is true)
#
# All of them are full paths. CHELPER_ROOT, the directory of the project, has to be set.
function(chelper_setting VARIABLE KEY DEFAULT)
    set(VALUE "${DEFAULT}")
    if(EXISTS "${CHELPER_ROOT}/chelper.properties")
        file(STRINGS "${CHELPER_ROOT}/chelper.properties" LINES REGEX "^[ \t]*${KEY}[ \t]*[=:]")
        foreach(LINE ${LINES})
            string(REGEX REPLACE "^[ \t]*${KEY}[ \t]*[=:][ \t]*" "" FOUND "${LINE}")
            # the file escapes a few characters with a backslash
            string(REGEX REPLACE "\\\\(.)" "\\1" FOUND "${FOUND}")
            string(STRIP "${FOUND}" FOUND)
            if(NOT FOUND STREQUAL "")
                set(VALUE "${FOUND}")
            endif()
        endforeach()
    endif()
    set(${VARIABLE} "${VALUE}" PARENT_SCOPE)
endfunction()

chelper_setting(CHELPER_TASKS defaultDirectory tasks)
set(CHELPER_TASKS "${CHELPER_ROOT}/${CHELPER_TASKS}")
chelper_setting(CHELPER_SUBMISSION outputFile output/main.cpp)
set(CHELPER_SUBMISSION "${CHELPER_ROOT}/${CHELPER_SUBMISSION}")
chelper_setting(CHELPER_TESTS_ENABLED enableUnitTests false)
chelper_setting(CHELPER_TESTS testDirectory "")
if(CHELPER_TESTS_ENABLED STREQUAL "true" AND NOT CHELPER_TESTS STREQUAL "")
    set(CHELPER_TESTS "${CHELPER_ROOT}/${CHELPER_TESTS}")
else()
    set(CHELPER_TESTS "")
endif()
