package net.egork.chelper.tester;

/**
 * {@link RunTwiceInteractor} for tasks where the input starts with the number of test cases: that number
 * is repeated at the start of the second run.
 */
public class RunTwiceMultiInteractor implements Interactor {
    @Override
    public Verdict interact(String input, String expected, SolutionRunner runner) throws Exception {
        return runner.runTwice(input, expected, true);
    }
}
