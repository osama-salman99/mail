package work.osmosis.mail;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The app as the owner meets it: a fake osmosis-auth checks each cookie's signature with {@link #KEY}, as the
 * real one does, and answers the owner's as the owner. The app itself holds no key. Shared by the tests that
 * need the owner or nobody at all, so they run on one started app.
 */
@SpringBootTest(properties = {"management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:mail-owner-test", "spring.datasource.username=sa",
        "spring.datasource.password=",
        "mail.google.client-id=test-client-id", "mail.google.client-secret=test-client-not-secret",
        "mail.missed.ntfy-url=http://127.0.0.1:1/ntfy"})
@AutoConfigureMockMvc
public abstract class AsTheOwner {

    /** The contract's test key, owner {@code owner}, and its valid v1 cookie (expires in 2100). */
    protected static final String KEY = "test-signing-key-0123456789";
    protected static final String OWNER_VECTOR =
            "b3duZXI6NDEwMjQ0NDgwMDo0N2RlODcxNDA1MmFlN2VmMzgxMWQ1M2YwMWQ1ZmRmMWMyNGE1ZDc0MThjZjBmYmEzYWFjMTMyNjg5NjFjNzNh";
    static final FakeAuthServer AUTH = FakeAuthServer.start(KEY);

    @DynamicPropertySource
    static void lookup(DynamicPropertyRegistry registry) {
        registry.add("osmosis.auth.lookup-url", AUTH::url);
    }
}
