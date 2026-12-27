package dev.skillsgateway.server.vetting;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The {@code !`…`} spans of skill and command Markdown, which Claude Code runs as shell commands. */
final class InlineCommands {

    private static final Pattern SPAN = Pattern.compile("!`([^`\\n]+)`");

    record Command(String text, int line) {}

    private InlineCommands() {}

    static List<Command> of(String markdown) {
        List<Command> commands = new ArrayList<>();
        Matcher matcher = SPAN.matcher(InterruptibleText.of(markdown));
        int line = 1;
        int counted = 0;
        while (matcher.find()) {
            for (; counted < matcher.start(); counted++) {
                if (markdown.charAt(counted) == '\n') {
                    line++;
                }
            }
            commands.add(new Command(matcher.group(1), line));
        }
        return commands;
    }
}
