package net.egork.chelper.tester;

/**
 * You are the interactor: what you type in the console goes to the solution. A line "@@@" starts the
 * solution anew.
 */
public class StdinInteractor implements Interactor {
    @Override
    public Verdict interact(String input, String expected, SolutionRunner runner) throws Exception {
        return runner.stdin();
    }
}
