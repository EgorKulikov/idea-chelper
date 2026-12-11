package net.egork.chelper.tester;

/**
 * The other side of an interactive task. It is given the test and a {@link SolutionRunner}, starts the
 * solution with it (once, or several times for "run twice" tasks), talks to it and gives the verdict.
 *
 * <p>Ready-made interactors: {@link StdinInteractor} (you are the interactor, typing in the console),
 * {@link ExternalInteractor} (a program of the problem setters), {@link RunTwiceInteractor} and
 * {@link RunTwiceMultiInteractor}.
 *
 * @author egor@egork.net
 */
public interface Interactor {
    /**
     * @param input    the test
     * @param expected the expected output stored with the test, or null
     * @param runner   starts the solution and connects to it
     */
    Verdict interact(String input, String expected, SolutionRunner runner) throws Exception;
}
