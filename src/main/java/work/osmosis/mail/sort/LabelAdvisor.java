package work.osmosis.mail.sort;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Asks Claude where new senders belong. Words in past mail cannot tell that Shop is a shopping app or
 * that a company is a letting agent; Claude knows the companies. It is a Claude Code signed in inside a
 * container on the same host ({@code mail.claude.container}), reached with {@code docker exec}: no API
 * key, no tools, no saved session, none of that container's instruction files. What Claude is told comes
 * from {@link Guidance}: the owner's own instructions when the database holds them, else general ones.
 */
@Component
public class LabelAdvisor {

    /** One new sender: the filter's key (its site, or its address for a personal mailbox), and a sample of its subjects. */
    /** @param copiedSites the company sites in its Cc and Reply-To, which can say who an HR system writes for */
    public record Case(String key, Sender sender, List<String> subjects, List<String> copiedSites,
                       List<String> linkHosts) {
        public Case(String key, Sender sender, List<String> subjects) {
            this(key, sender, subjects, List.of(), List.of());
        }

        public Case(String key, Sender sender, List<String> subjects, List<String> copiedSites) {
            this(key, sender, subjects, copiedSites, List.of());
        }
    }

    /** Claude's answer for one sender: an existing label's name, or a new label to make, and why. */
    public record Advice(String label, String newLabel, String why) { }

    /** Claude could not be asked, or answered nonsense; the senders wait for the next pass. */
    public static class AdvisorException extends IOException {
        AdvisorException(String message) {
            super(message);
        }
    }

    /** Example senders shown per label. */
    static final int EXAMPLES = 8;

    private static final String SYSTEM = "You file email senders into a person's Gmail labels. Answer with JSON only.";

    private final ObjectMapper json = new ObjectMapper();
    private final String container;
    private final String binary;
    private final String model;
    private final Duration timeout;
    private final String user;
    private final String home;

    /**
     * @param user the user Claude Code runs as inside the container, or empty for the container's own
     * @param home that user's home folder, where its Claude sign-in lives, or empty to leave it as is
     */
    public LabelAdvisor(@Value("${mail.claude.container}") String container,
                        @Value("${mail.claude.binary}") String binary,
                        @Value("${mail.claude.model}") String model,
                        @Value("${mail.claude.timeout}") Duration timeout,
                        @Value("${mail.claude.user:}") String user,
                        @Value("${mail.claude.home:}") String home) {
        this.container = container;
        this.binary = binary;
        this.model = model;
        this.timeout = timeout;
        this.user = user == null ? "" : user.strip();
        this.home = home == null ? "" : home.strip();
    }

    /** Claude's answer per case key. Senders it skipped are missing from the map. */
    public Map<String, Advice> advise(Model labels, Guidance guidance, List<Case> cases) throws IOException, InterruptedException {
        return parse(run(prompt(labels, guidance, cases)));
    }

    /**
     * Claude's label per email, keyed by message id, for mail the rules could not place. Only these
     * emails are labelled: no filter is made from the answer.
     */
    public Map<String, Advice> adviseEmails(Model labels, Guidance guidance, List<Case> emails) throws IOException, InterruptedException {
        return parse(run(emailPrompt(labels, guidance, emails)));
    }

    static String emailPrompt(Model labels, Guidance guidance, List<Case> emails) {
        StringBuilder list = new StringBuilder();
        for (Case c : emails) {
            list.append("- key: ").append(c.key()).append('\n');
            list.append("  from: ").append(shortName(c.sender().name()))
                    .append('<').append(c.sender().address() == null ? "no address" : c.sender().address()).append(">\n");
            String subject = c.subjects().isEmpty() || c.subjects().getFirst() == null ? "" : c.subjects().getFirst();
            list.append("  subject: ").append(subject.length() > 140 ? subject.substring(0, 140) : subject).append('\n');
            if (!c.copiedSites().isEmpty()) {
                list.append("  also addressed to (Cc, Reply-To): ").append(String.join(", ", c.copiedSites())).append('\n');
            }
            if (!c.linkHosts().isEmpty()) {
                list.append("  links go to: ").append(String.join(", ", c.linkHosts())).append('\n');
            }
        }
        return Guidance.fill(guidance.emails(), Map.of("labels", labelList(labels), "emails", list.toString(),
                "personal", guidance.personal(), "jobs", guidance.jobs()));
    }

    /** One line per label, with up to {@link #EXAMPLES} of the sites filed there. */
    private static String labelList(Model labels) {
        StringBuilder p = new StringBuilder();
        Map<String, String> byName = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        labels.allLabels.forEach((id, name) -> byName.put(name, id));
        byName.forEach((name, id) -> {
            List<String> examples = labels.labelSites.getOrDefault(id, Set.of()).stream()
                    .filter(s -> !s.contains("@")).sorted().limit(EXAMPLES).toList();
            p.append("- ").append(name).append(examples.isEmpty() ? "" : ": " + String.join(", ", examples)).append('\n');
        });
        return p.toString();
    }

    /** A display name is the stranger's own free text: no longer than a subject, and followed by a space. */
    private static String shortName(String name) {
        if (name == null || name.isEmpty()) {
            return "";
        }
        return (name.length() > 140 ? name.substring(0, 140) : name) + " ";
    }

    static String prompt(Model labels, Guidance guidance, List<Case> cases) {
        StringBuilder list = new StringBuilder();
        for (Case c : cases) {
            list.append("- key: ").append(c.key()).append('\n');
            list.append("  from: ").append(shortName(c.sender().name()))
                    .append('<').append(c.sender().address()).append(">\n");
            if (c.sender().personal()) {
                list.append("  a personal mailbox\n");
            }
            list.append("  subjects:");
            for (String s : c.subjects()) {
                list.append("\n    ").append(s.length() > 140 ? s.substring(0, 140) : s);
            }
            list.append('\n');
        }
        return Guidance.fill(guidance.senders(), Map.of("labels", labelList(labels), "senders", list.toString(),
                "personal", guidance.personal(), "jobs", guidance.jobs()));
    }

    /** The answers in Claude's reply, which may come wrapped in prose or a code block. */
    static Map<String, Advice> parse(String reply) throws AdvisorException {
        int start = reply.indexOf('{');
        int end = reply.lastIndexOf('}');
        if (start < 0 || end < start) {
            throw new AdvisorException("Claude's reply held no JSON: " + clip(reply));
        }
        JsonNode answers;
        try {
            answers = new ObjectMapper().readTree(reply.substring(start, end + 1)).path("answers");
        } catch (JacksonException e) {
            throw new AdvisorException("Claude's reply was not valid JSON: " + clip(reply));
        }
        Map<String, Advice> out = new LinkedHashMap<>();
        for (JsonNode a : answers) {
            String key = text(a, "key");
            if (key != null) {
                out.put(key.toLowerCase(java.util.Locale.ROOT), new Advice(text(a, "label"), text(a, "newLabel"), text(a, "why")));
            }
        }
        return out;
    }

    /** The command that asks Claude: headless, no tools, nothing loaded from or saved to that user's setup. */
    List<String> command() {
        List<String> command = new ArrayList<>(List.of("docker", "exec", "-i"));
        if (!user.isEmpty()) {
            command.addAll(List.of("-u", user));
        }
        command.addAll(List.of("-w", "/tmp"));
        if (!home.isEmpty()) {
            command.addAll(List.of("-e", "HOME=" + home));
        }
        command.addAll(List.of(
                "-e", "DISABLE_AUTOUPDATER=1",
                "-e", "CLAUDE_CODE_DISABLE_CLAUDE_MDS=1",
                "-e", "CLAUDE_CODE_DISABLE_AUTO_MEMORY=1",
                container, binary, "-p", "--no-session-persistence", "--tools", "",
                "--setting-sources", "", "--strict-mcp-config", "--model", model,
                "--system-prompt", SYSTEM, "--output-format", "json"));
        return command;
    }

    /** Claude's reply text to the prompt. */
    String run(String prompt) throws IOException, InterruptedException {
        if (container.isBlank()) {
            throw new AdvisorException("No container to ask Claude in: set mail.claude.container (MAIL_CLAUDE_CONTAINER)");
        }
        Process process = new ProcessBuilder(command()).redirectErrorStream(true).start();
        CompletableFuture<byte[]> output = CompletableFuture.supplyAsync(() -> {
            try {
                return process.getInputStream().readAllBytes();
            } catch (IOException e) {
                return new byte[0];
            }
        });
        try (OutputStream in = process.getOutputStream()) {
            in.write(prompt.getBytes(StandardCharsets.UTF_8));
        }
        if (!process.waitFor(timeout.toSeconds(), TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AdvisorException("Claude did not answer within " + timeout.toSeconds() + " s");
        }
        String out = new String(output.join(), StandardCharsets.UTF_8);
        if (process.exitValue() != 0) {
            throw new AdvisorException("Claude could not be reached (exit " + process.exitValue() + "): " + clip(out));
        }
        JsonNode envelope;
        try {
            envelope = json.readTree(out.substring(Math.max(0, out.indexOf('{'))));
        } catch (JacksonException e) {
            throw new AdvisorException("Unexpected output from Claude Code: " + clip(out));
        }
        if (envelope.path("is_error").asBoolean(false)) {
            throw new AdvisorException("Claude answered with an error: " + clip(envelope.path("result").asText()));
        }
        return envelope.path("result").asText();
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() || v.asText().isBlank() ? null : v.asText().trim();
    }

    private static String clip(String s) {
        s = s.strip();
        return s.length() <= 300 ? s : s.substring(0, 300) + "…";
    }
}
