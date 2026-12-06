package net.egork.chelper.tester;

import net.egork.chelper.task.Test;

/**
 * Produces tests one at a time for stress testing. The tester calls {@link #generate(int)} with 0, 1, 2, ...
 * and runs the solution on each test until one of them fails; that test is then added to the task.
 * <p>
 * A test may have no expected output; then only crashes and what the checker says count. To compare with a
 * slow but obviously correct solution, compute the expected output in the generator.
 */
public interface TestGenerator {
    Test generate(int iteration);
}
