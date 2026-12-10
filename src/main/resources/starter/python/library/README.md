The library: modules that solutions import, as `from library.name import something`. A module a
solution imports is put into its submission, with what that module imports itself, and without
what the solution does not use of it: the functions, classes and variables nothing names. See
"the submission" in `tools/chelper.py` for how that is decided; a module with the line
`# chelper: keep` is put in whole.
