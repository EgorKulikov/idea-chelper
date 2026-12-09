package net.egork.chelper.codegeneration;

import com.intellij.openapi.project.Project;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The short pieces templates are filled with, kept in one file of the templates directory: each piece
 * starts after its "//=== name" line and runs to the next such line, without the blank lines at its end.
 * What is before the first piece is a comment. The Rust templates have the same file, snippets.rs.
 */
public final class Snippets {
    public static final String JAVA = "Snippets.template";
    public static final String KOTLIN = "SnippetsKotlin.template";
    private static final String START = "//===";

    private Snippets() {
    }

    public static Map<String, String> parse(String text) {
        Map<String, String> result = new HashMap<String, String>();
        if (text == null) {
            return result;
        }
        String name = null;
        StringBuilder piece = new StringBuilder();
        for (String line : text.replace("\r\n", "\n").split("\n", -1)) {
            if (line.startsWith(START)) {
                if (name != null) {
                    result.put(name, piece.toString().replaceAll("\\s+$", ""));
                }
                name = line.substring(START.length()).replace("=", "").trim();
                piece.setLength(0);
            } else {
                piece.append(line).append('\n');
            }
        }
        if (name != null) {
            result.put(name, piece.toString().replaceAll("\\s+$", ""));
        }
        return result;
    }

    /** The pieces of the project for the language; one the project's file does not have is the plugin's. */
    public static Map<String, String> of(Project project, boolean kotlin) {
        String name = kotlin ? KOTLIN : JAVA;
        Map<String, String> result = parse(CodeGenerationUtilities.bundledTemplate(name));
        result.putAll(parse(CodeGenerationUtilities.templateText(project, name)));
        return result;
    }

    /**
     * Puts the value in place of %name%. Where the placeholder is alone on its line the lines of the
     * value get the indentation of that line, and a null value takes the line away.
     */
    public static String fill(String template, String name, String value) {
        String placeholder = "%" + name + "%";
        Matcher matcher = Pattern.compile("(?m)^([ \\t]*)" + Pattern.quote(placeholder) + "[ \\t]*(\\r?\\n|$)")
                .matcher(template);
        StringBuffer result = new StringBuffer();
        while (matcher.find()) {
            String replacement = "";
            if (value != null) {
                StringBuilder lines = new StringBuilder();
                for (String line : value.split("\n", -1)) {
                    lines.append(line.isEmpty() ? "" : matcher.group(1) + line).append("\n");
                }
                lines.setLength(lines.length() - 1);
                replacement = lines + matcher.group(2);
            }
            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(result);
        return result.toString().replace(placeholder, value == null ? "" : value);
    }

    /** As {@link #fill}, but a line that mentions the placeholder goes away whole when there is no value. */
    public static String fillLine(String template, String name, String value) {
        if (value != null && !value.isEmpty()) {
            return template.replace("%" + name + "%", value);
        }
        return template.replaceAll("(?m)^.*" + Pattern.quote("%" + name + "%") + ".*(\\r?\\n|$)", "");
    }
}
