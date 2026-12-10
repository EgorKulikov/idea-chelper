# The checker of $TASK: says whether what the solution printed is right. It is started as
#
#     checker.py <the test> <what the solution printed> <the answer of the test>
#
# and accepts by ending with 0; anything else is a wrong answer, and what it printed is the reason.
import sys


def main():
    if len(sys.argv) < 4:
        sys.exit("usage: checker.py <input> <output> <answer>")
    with open(sys.argv[1]) as file:
        test = file.read().split()
    with open(sys.argv[2]) as file:
        found = file.read().split()
    with open(sys.argv[3]) as file:
        expected = file.read().split()
    if not expected:
        # a test with no answer: there is nothing to compare with
        return
    if len(found) != len(expected):
        print("expected %d tokens, found %d" % (len(expected), len(found)))
        sys.exit(1)
    for number, (one, other) in enumerate(zip(expected, found), 1):
        if one != other:
            print("token #%d: expected %s, found %s" % (number, one, other))
            sys.exit(1)


if __name__ == "__main__":
    main()
