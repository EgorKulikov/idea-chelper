The library: headers that solutions include, as `#include "name.hpp"`. A header a solution
includes is put into its submission, with what that header includes itself, and without what
the solution does not use of it: the functions, classes, variables and macros nothing names.
See the top of `tools/inliner.cpp` for how that is decided; a header with the line
`// chelper: keep` is put in whole.
