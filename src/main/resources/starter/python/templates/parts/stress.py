# The stress set of $TASK: prints a test. Stress Test starts it with the number of the test, 1, 2,
# 3, ..., and runs the solution on what it printed until a test fails; that test is then kept with
# the tests of the task. The answers come from brute.py, if the task has one; without it a test
# fails if the solution crashes, runs out of time, or its checker says so.
import random
import sys


def main():
    number = int(sys.argv[1]) if len(sys.argv) > 1 else 1
    random.seed(number)


if __name__ == "__main__":
    main()
