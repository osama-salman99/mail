package work.osmosis.mailsorter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import work.osmosis.mailsorter.gmail.GmailClient;
import work.osmosis.mailsorter.web.LabelRules.Condition;

class LabelRulesTest {

    @Test
    void readsTheSendersAndWhatALabelLeavesOut() {
        assertEquals(List.of("billing@globex.example", "transactional.globex.example"),
                LabelRules.alternatives("billing@globex.example OR transactional.globex.example"));
        assertEquals(List.of("a.com", "b.com"), LabelRules.alternatives("{a.com b.com}"));
        assertEquals(List.of(new Condition("has", true, List.of("icims")),
                        new Condition("subject", true, List.of("interview", "job"))),
                LabelRules.conditions("icims OR subject:{interview job}", true));
        assertEquals(List.of(new Condition("subject", true, List.of("interview", "job"))),
                LabelRules.conditions("-subject:{interview job}", false));
        assertEquals(List.of(new Condition("has", false, List.of("Wonka"))), LabelRules.conditions("\"Wonka\"", false));
    }

    @Test
    void sendersWithTheSameActionsShareOneRowAndTheSorterSaysWhichAreItsOwn() throws Exception {
        List<JsonNode> filters = List.of(
                filter("1", "{\"from\":\"a.com\"}", "{\"addLabelIds\":[\"L1\"],\"removeLabelIds\":[\"INBOX\"]}"),
                filter("2", "{\"from\":\"b.com OR c.com\"}", "{\"addLabelIds\":[\"L1\"],\"removeLabelIds\":[\"INBOX\"]}"),
                filter("3", "{\"from\":\"wonka.example\",\"negatedQuery\":\"icims\"}", "{\"addLabelIds\":[\"L1\"]}"),
                filter("4", "{\"from\":\"d.com\"}", "{\"addLabelIds\":[\"L1\"]}"),
                filter("5", "{\"to\":\"x@e.com\"}", "{\"addLabelIds\":[\"L1\"]}"),
                filter("6", "{\"to\":\"y@e.com\"}", "{\"addLabelIds\":[\"L1\"]}"));
        List<GmailClient.Label> labels = List.of(new GmailClient.Label("L2", "Zeta", "user"),
                new GmailClient.Label("L1", "alpha", "user"), new GmailClient.Label("INBOX", "INBOX", "system"));

        var out = LabelRules.build(labels, filters, Set.of("4"));

        assertEquals(List.of("alpha", "Zeta"), out.stream().map(LabelRules.LabelView::name).toList());
        var rules = out.get(0).rules();
        assertEquals(4, rules.size());
        assertEquals(List.of("a.com", "b.com", "c.com"), rules.get(0).when().get(0).values());
        assertEquals(List.of("archive"), rules.get(0).also());
        assertEquals(List.of(new Condition("from", false, List.of("wonka.example")),
                new Condition("has", true, List.of("icims"))), rules.get(1).when());
        assertEquals(true, rules.get(2).sorter());
        assertEquals(List.of(new Condition("to", false, List.of("x@e.com", "y@e.com"))), rules.get(3).when());
        assertEquals(List.of(), out.get(1).rules());
    }

    private static JsonNode filter(String id, String criteria, String action) throws Exception {
        return new ObjectMapper().readTree("{\"id\":\"" + id + "\",\"criteria\":" + criteria + ",\"action\":" + action + "}");
    }
}
