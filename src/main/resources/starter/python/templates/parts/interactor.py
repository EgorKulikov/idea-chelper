# The interactor of $TASK: talks to the solution. It is started as
#
#     interactor.py <the test> <a file it may write to> <the answer of the test>
#
# What it prints the solution reads, and what the solution prints it reads: print(..., flush=True)
# every message. It accepts by ending with 0; anything else is a wrong answer. What it wants to say
# to you goes to sys.stderr.
import sys


def main():
    if len(sys.argv) < 2:
        sys.exit("usage: interactor.py <input> [<output> [<answer>]]")
    with open(sys.argv[1]) as file:
        test = file.read().split()


if __name__ == "__main__":
    main()
