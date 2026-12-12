# The two runs of $TASK: the solution is run twice, and the second run is given what the first one
# printed. This is an interactor, started as
#
#     run_twice.py <the test> <a file it may write to> <the answer of the test>
#
# What it prints the solution reads, and what the solution prints it reads. The line "##chelper next"
# ends the run of the solution and starts the next one: this program is then sent the rest of what
# the run printed and the line "##chelper end", and what it prints from there on goes to the new run.
# It accepts by ending with 0; anything else is a wrong answer, and what it said to sys.stderr is
# the reason. What the last run printed is then checked as the output of the test.
#
# As it is, the first run reads "first" and the test, and the second one "second" and what the first
# run printed. Change it to what the statement says.
import re
import sys

# whether the test starts with the number of test cases: the second run is then given it too,
# after "second"
MULTI_TEST = False

# The test and what the solution prints are bytes here, passed on as they are: only "\n" ends a line,
# and the "\r" a line may have before it is not of the line.
solution = sys.stdin.buffer
out = sys.stdout.buffer


def lines(text):
    found = text.split(b"\n")
    if not found[-1]:
        # nothing follows the last line end
        found.pop()
    return [line[:-1] if line.endswith(b"\r") else line for line in found]


def send(line):
    out.write(line + b"\n")


def main():
    if len(sys.argv) < 2:
        sys.exit("usage: run_twice.py <input> [<output> [<answer>]]")
    with open(sys.argv[1], "rb") as file:
        test = lines(file.read())
    if test and test[0].strip(b" \t\r\f\v") == b"first":
        # statements show the test with it
        test = test[1:]
    send(b"first")
    for line in test:
        send(line)
    send(b"##chelper next")
    out.flush()
    printed = []
    for line in solution:
        line = lines(line)[0]
        if line == b"##chelper end":
            break
        printed.append(line)
    else:
        # the first run failed or took too long: there is no second one
        sys.exit("the first run was not ended with ##chelper end")
    send(b"second")
    # the first token of the test; a test with nothing in it has none, and none is sent
    count = re.search(rb"[^ \t\n\r\f]+", b"\n".join(test))
    if MULTI_TEST and count:
        send(count.group())
    for line in printed:
        send(line)
    out.flush()


if __name__ == "__main__":
    main()
