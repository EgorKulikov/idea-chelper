package net.egork.chelper.task;


import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import net.egork.chelper.util.InputReader;
import net.egork.chelper.util.OutputWriter;

/**
 * @author Egor Kulikov (kulikov@devexperts.com)
 */
public class Test {
    public final int index;
    public final String input;
    public final String output;
    public final boolean active;
    /**
     * Name of the test, which is the name of its files (1.in, _3.in, big.in); null for a test that has no
     * files yet, or comes from a test class or a task of the old layout.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public final String name;

    public Test(String input) {
        this(input, null);
    }

    public Test(String input, String output) {
        this(input, output, -1);
    }

    public Test(String input, String output, int index) {
        this(input, output, index, true);
    }

    @JsonCreator
    public Test(@JsonProperty("input") String input,
                @JsonProperty("output") String output,
                @JsonProperty("index") int index,
                @JsonProperty("active") boolean active) {
        this(input, output, index, active, null);
    }

    public Test(String input, String output, int index, boolean active, String name) {
        this.input = input;
        this.output = output;
        this.index = index;
        this.active = active;
        this.name = name;
    }

    /** What the test is called in the test tree and in messages: its name, or its number from 1. */
    public String displayName() {
        return name != null ? name : Integer.toString(index + 1);
    }

    public Test setName(String name) {
        return new Test(input, output, index, active, name);
    }

    public Test setContent(String input, String output) {
        return new Test(input, output, index, active, name);
    }

    @Override
    public String toString() {
        String inputRepresentation = input.replace('\n', ' ');
        inputRepresentation = inputRepresentation.length() > 15 ? inputRepresentation.substring(0, 12) + "..." :
                inputRepresentation;
        return "Test #" + displayName() + ": " + inputRepresentation;
    }

    public Test setIndex(int index) {
        return new Test(input, output, index, active, name);
    }

    public Test setActive(boolean active) {
        return new Test(input, output, index, active, name);
    }

    public void saveTest(OutputWriter out) {
        out.printLine(index);
        out.printString(input);
        out.printString(output);
        out.printBoolean(active);
    }

    public static Test loadTest(InputReader in) {
        int index = in.readInt();
        String input = in.readString();
        String output = in.readString();
        boolean active = in.readBoolean();
        return new Test(input, output, index, active);
    }
}
