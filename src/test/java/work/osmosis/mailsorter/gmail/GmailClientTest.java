package work.osmosis.mailsorter.gmail;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
}
