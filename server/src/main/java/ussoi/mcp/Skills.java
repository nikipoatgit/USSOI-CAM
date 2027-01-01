package ussoi.mcp;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ussoi.db.McpStore.Rights;
import ussoi.http.ApiResponse;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Guides for AI agents: how to do a task with the tools. Each is a file {@code skills/<name>/SKILL.md} in the format of
 * agentskills.io, with only {@code name} and {@code description} on top. Agents differ in what they know, so the same
 * text is offered as a skill, a prompt, a resource and by the tool get_guide.
 */
public final class Skills {
    /** What a link must allow for each guide. In the order of the lists. */
    private static final Map<String, Predicate<Rights>> ALL = new LinkedHashMap<>();
    static {
        for (String name : List.of("check-phone", "phone-report", "watch-phone")) ALL.put(name, rights -> true);
        for (String name : List.of("show-video", "find-phone", "record-video", "set-up-alerts")) ALL.put(name, Rights::control);
        ALL.put("look-around", Rights::pictures);
        ALL.put("find-files", Rights::files);
        ALL.put("run-commands", Rights::shell);
    }
    private static final String MARKDOWN = "text/markdown";

    /**
     * One guide.
     *
     * @param text the whole file
     */
    public record Skill(String name, String description, String text) {
        String uri() {
            return Skills.uri(name);
        }

        /** What follows the lines on top. */
        private String body() {
            return text.substring(text.indexOf("\n---\n") + 5).strip();
        }
    }

    private final List<Skill> skills = ALL.keySet().stream().map(Skills::load).toList();

    /** The guides that a link can follow. */
    List<Skill> of(Rights rights) {
        return skills.stream().filter(skill -> ALL.get(skill.name).test(rights)).toList();
    }

    static String uri(String name) {
        return "skill://" + name + "/SKILL.md";
    }

    private static Skill load(String name) {
        try (InputStream in = Skills.class.getResourceAsStream("/skills/" + name + "/SKILL.md")) {
            if (in == null) throw new IllegalStateException("the skill " + name + " is missing");
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            String[] lines = text.split("\n", 5);
            if (!lines[1].equals("name: " + name) || !lines[2].startsWith("description: ") || !lines[3].equals("---")) {
                throw new IllegalStateException("the top of the skill " + name + " is not valid");
            }
            return new Skill(name, lines[2].substring("description: ".length()), text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ---- Answers of the protocol ----

    /** For {@code skills/list}. */
    static ObjectNode entries(List<Skill> skills) {
        ObjectNode out = ApiResponse.object().put("resultType", "complete");
        ArrayNode all = out.putArray("skills");
        skills.forEach(s -> describe(all.addObject(), s));
        return out;
    }

    /** For {@code skills/get}. */
    static ObjectNode entry(Skill skill) {
        ObjectNode out = ApiResponse.object().put("resultType", "complete");
        describe(out.putObject("skill"), skill);
        return out;
    }

    private static void describe(ObjectNode out, Skill skill) {
        byte[] bytes = skill.text.getBytes(StandardCharsets.UTF_8);
        out.put("uri", skill.uri());
        out.putObject("frontmatter").put("name", skill.name).put("description", skill.description);
        out.putArray("resources").addObject().put("uri", skill.uri()).put("digest", "sha256:" + sha256(bytes)).put("size", bytes.length);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);  // every Java has it
        }
    }

    /** For {@code resources/list}. */
    static ObjectNode resources(List<Skill> skills) {
        ObjectNode out = ApiResponse.object();
        ArrayNode all = out.putArray("resources");
        skills.forEach(s -> all.addObject().put("uri", s.uri()).put("name", s.name).put("description", s.description).put("mimeType", MARKDOWN));
        return out;
    }

    /** For {@code resources/read}. */
    static ObjectNode contents(Skill skill) {
        ObjectNode out = ApiResponse.object();
        out.putArray("contents").addObject().put("uri", skill.uri()).put("mimeType", MARKDOWN).put("text", skill.text);
        return out;
    }

    /** For {@code prompts/list}. */
    static ObjectNode prompts(List<Skill> skills) {
        ObjectNode out = ApiResponse.object();
        ArrayNode all = out.putArray("prompts");
        skills.forEach(s -> all.addObject().put("name", s.name).put("description", s.description));
        return out;
    }

    /** For {@code prompts/get}. */
    static ObjectNode prompt(Skill skill) {
        ObjectNode out = ApiResponse.object().put("description", skill.description);
        out.putArray("messages").addObject().put("role", "user").putObject("content").put("type", "text").put("text", skill.body());
        return out;
    }
}
