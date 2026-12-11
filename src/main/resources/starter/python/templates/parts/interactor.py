# The interactor of $TASK: talks to the solution. It is started as
#
#     interactor.py <the test> <a file it may write to> <the answer of the test>
#
# What it prints the solution reads, and what the solution prints it reads: print(..., flush=True)
# every message. It accepts by ending with 0; anything else is a wrong answer, and what it said to
# sys.stderr is the reason.
#
# It can have the solution ended and started anew: after the line "##chelper next" the solution gets
# the end of its input, this program is sent the rest of what that run printed and then the line
# "##chelper end", and what it prints from there on goes to a new run of the solution.
import sys


def main():
    if len(sys.argv) < 2:
        sys.exit("usage: interactor.py <input> [<output> [<answer>]]")
    with open(sys.argv[1]) as file:
        test = file.read().split()


if __name__ == "__main__":
    main()
