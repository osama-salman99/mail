package work.osmosis.mail;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The app as a signed-in user meets it: osmosis-auth (a fake one here, checking each cookie's signature with
 * {@link #KEY} as the real one does) answers with each user's privileges. Shared
 * by the tests that need it, so they run on one started app; the fake answers for the whole test run.
 */
@SpringBootTest(properties = {"management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:mail-guest-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "mail.missed.ntfy-url=http://127.0.0.1:1/ntfy"})
@AutoConfigureMockMvc
abstract class WithFakeAuth {

    static final String KEY = "guest-test-key";
    static final FakeAuthServer AUTH = FakeAuthServer.start(KEY);

    @DynamicPropertySource
    static void lookup(DynamicPropertyRegistry registry) {
        registry.add("osmosis.auth.lookup-url", AUTH::url);
    }
}
