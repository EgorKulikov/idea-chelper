# More tests of $TASK, made by a program instead of kept in files: a maximal test, say. They are
# run after the tests of the task every time. Started with no arguments it prints how many tests
# it has; started with the number of one, 1, 2, 3, ..., it prints that test. The answers come from
# brute.py, if the task has one; without it a test fails if the solution crashes, runs out of
# time, or its checker says so.
import random
import sys

TESTS = 1


def main():
    if len(sys.argv) < 2:
        print(TESTS)
        return
    number = int(sys.argv[1])
    # the same test every time
    random.seed(239 + number)


if __name__ == "__main__":
    main()
