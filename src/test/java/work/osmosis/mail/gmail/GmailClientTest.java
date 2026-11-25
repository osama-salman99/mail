package work.osmosis.mail.gmail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class GmailClientTest {

    @Test
    void theQuotaErrorFromTheFirstRelearnIsRetried() {
        // A rate-limit body of the kind Google sends, which once stopped a relearn.
        String body = "{\"error\":{\"code\":403,\"message\":\"Quota exceeded for quota metric 'Total Query Cost' "
                + "and limit 'Units per minute per user' of service 'gmail.googleapis.com'\","
                + "\"status\":\"PERMISSION_DENIED\",\"details\":[{\"reason\":\"RATE_LIMIT_EXCEEDED\"}]}}";
        assertTrue(GmailClient.isRateLimited(403, body));
        assertTrue(GmailClient.isRateLimited(429, ""));
        assertTrue(GmailClient.isRateLimited(403, "{\"error\":{\"errors\":[{\"reason\":\"userRateLimitExceeded\"}]}}"));
    }

    @Test
    void aRealPermissionProblemIsNot() {
        assertFalse(GmailClient.isRateLimited(403, "{\"error\":{\"message\":\"Request had insufficient authentication scopes.\"}}"));
        assertFalse(GmailClient.isRateLimited(404, "Quota exceeded"));
    }

    @Test
    void aLabelsGmailColourIsRead() throws Exception {
        var mapper = new ObjectMapper();
        var coloured = GmailClient.label(mapper.readTree("""
                {"id":"Label_9","name":"Banking/Northbank","type":"user",
                 "color":{"textColor":"#ffffff","backgroundColor":"#000000"}}"""));
        assertEquals("#000000", coloured.background());
        assertEquals("#ffffff", coloured.text());

        var plain = GmailClient.label(mapper.readTree("{\"id\":\"Label_1\",\"name\":\"Orders\",\"type\":\"user\"}"));
        assertNull(plain.background());
        assertNull(plain.text());
    }

    @Test
    void arrivedMailCountsAsNewButSentAndDraftedMailDoesNot() throws Exception {
        var mapper = new ObjectMapper();
        assertTrue(GmailClient.hasIncoming(mapper.readTree("""
                {"history":[{"messagesAdded":[{"message":{"id":"a","labelIds":["DRAFT"]}}]},
                            {"messagesAdded":[{"message":{"id":"b","labelIds":["INBOX","UNREAD"]}}]}]}""")));
        assertFalse(GmailClient.hasIncoming(mapper.readTree("""
                {"history":[{"messagesAdded":[{"message":{"id":"a","labelIds":["SENT"]}}]}]}""")));
        assertFalse(GmailClient.hasIncoming(mapper.readTree("{\"historyId\":\"42\"}")), "nothing changed");
    }

    @Test
    void linkHostsAreReadFromEveryTextPartWithoutPaths() {
        var mapper = new ObjectMapper();
        String html = java.util.Base64.getUrlEncoder().encodeToString(
                "<a href=\"https://vandelay.careers.hibob.com/portal?token=secret\">Open</a> https://www.hibob.com"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String image = java.util.Base64.getUrlEncoder().encodeToString("https://tracker.example.com".getBytes());
        var payload = mapper.readTree("{\"mimeType\":\"multipart/alternative\",\"parts\":["
                + "{\"mimeType\":\"text/html\",\"body\":{\"data\":\"" + html + "\"}},"
                + "{\"mimeType\":\"image/png\",\"body\":{\"data\":\"" + image + "\"}}]}");
        java.util.Set<String> hosts = new java.util.LinkedHashSet<>();

        GmailClient.collectHosts(payload, hosts);

        assertEquals(java.util.List.of("vandelay.careers.hibob.com", "www.hibob.com"), java.util.List.copyOf(hosts));
    }
}
