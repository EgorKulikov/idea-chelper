package net.egork.chelper.tester;

/**
 * The interactor is a program of the problem setters: the command line the task has for it
 * ("External" in the dialog of the task, externalInteractor in its file). With "{solution}" in it the
 * program is a testing tool that starts the solution itself. See {@link SolutionRunner#externalInteractor}.
 */
public class ExternalInteractor implements Interactor {
    @Override
    public Verdict interact(String input, String expected, SolutionRunner runner) throws Exception {
        return runner.externalInteractor(runner.externalCommand(), input, expected);
    }
}
