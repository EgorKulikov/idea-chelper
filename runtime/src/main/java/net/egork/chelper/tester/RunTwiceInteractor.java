package net.egork.chelper.tester;

/**
 * For "run twice" tasks with a single test per run: the solution is run on "first" followed by the test,
 * then on "second" followed by what the first run printed, and the output of the second run is checked.
 */
public class RunTwiceInteractor implements Interactor {
    @Override
    public Verdict interact(String input, String expected, SolutionRunner runner) throws Exception {
        return runner.runTwice(input, expected, false);
    }
}
