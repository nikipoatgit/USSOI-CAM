package ussoi;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class UpdateCheckerTest {
    private static ArrayNode releases(String... tags) {
        ArrayNode list = new ObjectMapper().createArrayNode();
        for (String tag : tags) list.addObject().put("tag_name", tag).put("prerelease", false);
        return list;
    }

    @Test
    void theHighestServerReleaseCounts() {
        assertEquals("3.10.0", UpdateChecker.newest("3.0.0", releases("server-3.2.0", "server-3.10.0", "server-2.9.9")));
    }

    @Test
    void appsPrereleasesAndOldOnesDoNot() {
        assertNull(UpdateChecker.newest("3.0.0", releases("9.0.0", "nightly", "server-3.0.0", "server-9.0")));
        ArrayNode early = releases();
        early.addObject().put("tag_name", "server-9.0.0").put("prerelease", true);
        assertNull(UpdateChecker.newest("3.0.0", early));
        assertNull(UpdateChecker.newest("3.0.0", new ObjectMapper().createObjectNode().put("message", "rate limit")));
    }
}
