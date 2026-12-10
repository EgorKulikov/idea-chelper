# The short pieces the templates are filled with. Each starts at its "#=== name" line and runs to the
# next one; blank lines at its end are dropped. A file of that name next to this one (single.py,
# main/file_in.py) is used instead of the piece if it is there.
#
# single, multi_number, multi_eof: $INVOKE, by how the tests of the task are read
# classic, interactive: $INTERACTIVE
# main/stdin, main/file_in, main/regex: $INPUT, by where the input of the task comes from
# main/stdout, main/file_out: $OUTPUT
#
# A task that reads or writes a file does so on the judge only: run here, where CHELPER_LOCAL is in
# the environment, it uses the standard streams as every other task does, which is where the tester
# gives it a test.

#=== single
    solve()

#=== multi_number
    for _ in range(int(input())):
        solve()

#=== multi_eof
    while True:
        try:
            solve()
        except EOFError:
            break

#=== classic
def input():
    # a line of the input without its end, faster than the builtin
    line = sys.stdin.readline()
    if not line:
        raise EOFError
    return line.rstrip("\r\n")

#=== interactive
# an interactive task: print(..., flush=True), so that what is printed is sent before reading

#=== main/stdin

#=== main/stdout

#=== main/file_in
    import os
    if "CHELPER_LOCAL" not in os.environ:
        sys.stdin = open("$IN_FILE", "r")

#=== main/file_out
    import os
    if "CHELPER_LOCAL" not in os.environ:
        sys.stdout = open("$OUT_FILE", "w")

#=== main/regex
    import os
    if "CHELPER_LOCAL" not in os.environ:
        import re
        # the input is the file of this directory with a name like that, the newest of them
        found = [name for name in os.listdir(".") if re.fullmatch("$PATTERN", name)]
        sys.stdin = open(max(found, key=os.path.getmtime), "r")
