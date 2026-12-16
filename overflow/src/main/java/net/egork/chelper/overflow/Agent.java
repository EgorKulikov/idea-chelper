package net.egork.chelper.overflow;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;

/**
 * Has integer overflow fail a test: given to the JVM of a test run as {@code -javaagent:<this jar>}, it
 * has the classes of the solution, and of what the solution uses, rewritten as they are loaded, so that
 * the arithmetic of int and long and the casts to a narrower type are done by {@link Checked}, which
 * throws where the result does not fit. See {@link Rewriter} for what is rewritten and what is not.
 *
 * <p>The argument of the agent names what is left as it is, beside what always is: prefixes of class
 * names, separated by commas ({@code =lib.hash.,lib.Random}).
 *
 * <p>Nothing here names the library that reads and writes classes: the JVM appends this jar to the class
 * path of the program, after what the program has there, and a program that brings an older copy of that
 * library would have it used in the place of the one in this jar, which then reads none of its classes;
 * and a program that brings none would find the one of this jar. So that library, and what rewrites with
 * it, are in a directory of the jar ({@code apart}) that only a loader made here looks into, and it
 * looks nowhere else.
 */
public final class Agent {
    private Agent() {
    }

    public static void premain(String arguments, Instrumentation instrumentation) throws Exception {
        List<String> left = new ArrayList<>();
        if (arguments != null) {
            for (String prefix : arguments.split(",")) {
                if (!prefix.trim().isEmpty()) {
                    left.add(prefix.trim().replace('.', '/'));
                }
            }
        }
        if (!left.isEmpty()) {
            // said, so that a check that is switched off for a class is not taken for one that found nothing
            System.err.println("CHelper: integer overflow is not checked in the classes whose names start with " +
                String.join(", ", left).replace('/', '.'));
        }
        URL jar = Agent.class.getProtectionDomain().getCodeSource().getLocation();
        // never closed: it is used for as long as classes are loaded
        ClassLoader apart = new URLClassLoader(new URL[] {new URL("jar:" + jar + "!/apart/")}, ClassLoader.getPlatformClassLoader());
        Object rewriter = Class.forName("net.egork.chelper.overflow.Rewriter", true, apart)
            .getConstructor(String[].class, Class.class)
            .newInstance(left.toArray(new String[0]), Checked.class);
        instrumentation.addTransformer((ClassFileTransformer) rewriter);
    }
}
