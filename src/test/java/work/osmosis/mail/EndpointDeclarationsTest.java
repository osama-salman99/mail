package work.osmosis.mail;

import static org.assertj.core.api.Assertions.assertThat;

import eu.osmosis.auth.core.PublicEndpoint;
import eu.osmosis.auth.core.RequiresPrivilege;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Every endpoint says who may use it. Only the privacy page is public (it names the site it runs on, filled
 * in when served); the rest that stays open without signing in (the notification worker, the icons) are files. auth-core refuses to start a service
 * with an undeclared endpoint; this pins which privilege each one needs, so a change shows up here.
 *
 * <p>Same properties as {@link OwnerWithoutOsmosisAuthTest}, so both run on one application context.
 */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=" + OwnerWithoutOsmosisAuthTest.KEY, "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:mail-owner-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "osmosis.auth.lookup-url=http://127.0.0.1:1/api/me",
        "mail.google.client-id=test-client-id", "mail.google.client-secret=test-client-not-secret",
        "mail.missed.ntfy-url=http://127.0.0.1:1/ntfy"})
@AutoConfigureMockMvc
class EndpointDeclarationsTest {

    /** The library's own two endpoints: /version (public) and /osmosis/me (mail:*), decided by auth-core. */
    private static final List<String> LIBRARY_CONTROLLERS = List.of(
            "eu.osmosis.version.core.VersionController", "eu.osmosis.auth.core.OsmosisMeController");

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @Test
    void everyEndpointSaysWhoMayUseIt() {
        List<String> undeclared = new ArrayList<>();
        Map<String, String> rules = new TreeMap<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> e : mappings.getHandlerMethods().entrySet()) {
            HandlerMethod hm = e.getValue();
            String type = hm.getBeanType().getName();
            if (type.startsWith("org.springframework.") || LIBRARY_CONTROLLERS.contains(type)) continue;
            String rule = ruleOf(hm);
            if (rule == null) undeclared.add(e.getKey() + " " + type + "#" + hm.getMethod().getName());
            for (String method : methods(e.getKey())) {
                for (String path : e.getKey().getPatternValues()) rules.put(method + " " + path, rule);
            }
        }
        assertThat(undeclared).as("endpoints with neither @RequiresPrivilege nor @PublicEndpoint").isEmpty();
        Map<String, String> expected = new TreeMap<>(Map.ofEntries(
                // The page itself: anyone with any privilege here loads it.
                Map.entry("GET /api/csrf", "mail:*"),
                Map.entry("GET /api/push/key", "mail:*"),
                // Google's consent screen links to it.
                Map.entry("GET /privacy.html", "public"),
                // Reading what the service did.
                Map.entry("GET /api/state", "mail:view"),
                Map.entry("GET /api/labels", "mail:view"),
                // Every change: to Gmail, to the service, to whose Gmail it is, to where notices go.
                Map.entry("POST /api/filters/{id}/undo", "mail:edit"),
                Map.entry("POST /api/filters/{id}/decide-again", "mail:edit"),
                Map.entry("POST /api/filters/{id}/move", "mail:edit"),
                Map.entry("POST /api/emails/{id}/checked", "mail:edit"),
                Map.entry("POST /api/emails/{id}/move", "mail:edit"),
                Map.entry("POST /api/check", "mail:edit"),
                Map.entry("POST /api/relearn", "mail:edit"),
                Map.entry("POST /api/disconnect", "mail:edit"),
                Map.entry("PUT /api/push/subscription", "mail:edit"),
                Map.entry("GET /oauth/start", "mail:edit"),
                Map.entry("GET /oauth/callback", "mail:edit")));
        assertThat(rules).isEqualTo(expected);
    }

    /** The effective declaration, the way auth-core reads it: the method's own, else the class's. */
    private static String ruleOf(HandlerMethod hm) {
        RequiresPrivilege onMethod = hm.getMethodAnnotation(RequiresPrivilege.class);
        if (onMethod != null) return String.join(" or ", onMethod.value());
        if (hm.hasMethodAnnotation(PublicEndpoint.class)) return "public";
        RequiresPrivilege onClass = AnnotatedElementUtils.findMergedAnnotation(hm.getBeanType(), RequiresPrivilege.class);
        if (onClass != null) return String.join(" or ", onClass.value());
        if (AnnotatedElementUtils.hasAnnotation(hm.getBeanType(), PublicEndpoint.class)) return "public";
        return null;
    }

    private static List<String> methods(RequestMappingInfo info) {
        List<String> out = new ArrayList<>();
        info.getMethodsCondition().getMethods().forEach(m -> out.add(m.name()));
        if (out.isEmpty()) out.add("ANY");
        return out;
    }
}
