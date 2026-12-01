package br.com.aloi.tokenprovider;

import br.com.aloi.domain.AccountCredentials;
import org.bson.Document;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpHeaders;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CredentialProviderTest {
    private final ProviderSettings settings = new ProviderSettings(
            "mongodb://localhost:27017", "4shared", "accounts", "consumer-key", "consumer-secret",
            Duration.ofMinutes(50));

    @Test
    void readsLegacyAccessorFieldsAndRootFolder() {
        Document account = new Document("rootFolderId", "root-123")
                .append("accessor", new Document("accessToken", "token-value")
                        .append("tokenSecret", "token-secret")
                        .append("created", Date.from(Instant.parse("2026-10-16T12:00:00Z"))));

        AccountCredentials result = CredentialProvider.fromAccountDocument("user@example.test", account,
                settings, Instant.parse("2026-10-16T12:20:00Z"));

        assertEquals("token-value", result.accessToken());
        assertEquals("token-secret", result.accessTokenSecret());
        assertEquals("root-123", result.rootFolderId());
        assertEquals("consumer-key", result.consumerKey());
    }

    @Test
    void rejectsIncompleteOAuthPair() {
        Document account = new Document("accessor", new Document("accessToken", "only-token"));
        assertThrows(CredentialException.class, () -> CredentialProvider.fromAccountDocument(
                "user@example.test", account, settings, Instant.now()));
    }

    @Test
    void rejectsStaleAccessorUsingLegacyFiftyMinuteRule() {
        Document account = new Document("accessor", new Document("accessToken", "token")
                .append("tokenSecret", "secret")
                .append("created", Date.from(Instant.parse("2026-10-16T12:00:00Z"))));

        CredentialException error = assertThrows(CredentialException.class,
                () -> CredentialProvider.fromAccountDocument("user@example.test", account, settings,
                        Instant.parse("2026-10-16T12:51:00Z")));
        assertTrue(error.getMessage().contains("reauthorization"));
        assertTrue(CredentialProvider.requiresAuthorization(account, settings,
                Instant.parse("2026-10-16T12:51:00Z")));
    }

    @Test
    void startsAuthorizationWhenAccountDoesNotExist() {
        assertTrue(CredentialProvider.requiresAuthorization(null, settings, Instant.now()));
    }

    @Test
    void doesNotStartAuthorizationForUsableStoredAccessor() {
        Document account = new Document("rootFolderId", "root-123")
                .append("accessor", new Document("accessToken", "token")
                        .append("tokenSecret", "secret")
                        .append("created", Date.from(Instant.parse("2026-10-16T12:00:00Z"))));
        assertFalse(CredentialProvider.requiresAuthorization(account, settings,
                Instant.parse("2026-10-16T12:20:00Z")));
    }

    @Test
    void credentialStringNeverContainsSecretValues() {
        AccountCredentials result = new AccountCredentials("user", "key", "consumer-secret", "token",
                "token-secret", "root");
        assertFalse(result.toString().contains("consumer-secret"));
        assertFalse(result.toString().contains("token-secret"));
        assertFalse(result.toString().contains("token"));
    }

    @Test
    void parsesOAuthCallbackQueryWithoutLosingPlusCharacters() {
        var callback = OAuthAuthorizationClient.parseForm("oauth_token=a%2Bb&oauth_verifier=x%2Fy%3D");
        assertEquals("a+b", callback.get("oauth_token"));
        assertEquals("x/y=", callback.get("oauth_verifier"));
    }

    @Test
    void extractsResponseCookiesCorrectly() {
        HttpHeaders headers = HttpHeaders.of(
                Map.of("Set-Cookie", List.of(
                        "session_id=abc123xyz; Domain=.4shared.com; Path=/; Secure; HttpOnly; Max-Age=3600",
                        "tracker=trk456; Path=/sub"
                )),
                (k, v) -> true
        );
        URI requestUri = URI.create("https://api.4shared.com/v1_2/oauth/authorize");

        List<Document> docs = OAuthAuthorizationClient.extractResponseCookies(headers, requestUri);
        assertEquals(2, docs.size());

        Document session = docs.stream().filter(d -> "session_id".equals(d.getString("name"))).findFirst().orElseThrow();
        assertEquals("abc123xyz", session.getString("value"));
        assertEquals(".4shared.com", session.getString("domain"));
        assertEquals("/", session.getString("path"));
        assertTrue(session.getBoolean("secure"));
        assertTrue(session.getBoolean("httpOnly"));
        assertNotNull(session.get("expires"));

        Document tracker = docs.stream().filter(d -> "tracker".equals(d.getString("name"))).findFirst().orElseThrow();
        assertEquals("trk456", tracker.getString("value"));
        assertEquals("api.4shared.com", tracker.getString("domain"));
        assertEquals("/sub", tracker.getString("path"));
        assertFalse(tracker.getBoolean("secure"));
    }

    @Test
    void mergesResponseCookiesUpdatingExistingAndAddingNew() {
        Document existing1 = new Document("name", "session_id")
                .append("value", "old_session")
                .append("domain", ".4shared.com")
                .append("path", "/");
        Document existing2 = new Document("name", "persist_id")
                .append("value", "persist_val")
                .append("domain", ".4shared.com")
                .append("path", "/");

        Document updatedSession = new Document("name", "session_id")
                .append("value", "new_session")
                .append("domain", ".4shared.com")
                .append("path", "/")
                .append("secure", true);
        Document brandNew = new Document("name", "new_cookie")
                .append("value", "new_val")
                .append("domain", ".4shared.com")
                .append("path", "/");

        List<Document> merged = OAuthAuthorizationClient.mergeCookies(
                List.of(existing1, existing2),
                List.of(updatedSession, brandNew)
        );

        assertEquals(3, merged.size());
        Document session = merged.stream().filter(d -> "session_id".equals(d.getString("name"))).findFirst().orElseThrow();
        assertEquals("new_session", session.getString("value"));
        assertTrue(session.getBoolean("secure"));

        Document persist = merged.stream().filter(d -> "persist_id".equals(d.getString("name"))).findFirst().orElseThrow();
        assertEquals("persist_val", persist.getString("value"));

        Document newlyAdded = merged.stream().filter(d -> "new_cookie".equals(d.getString("name"))).findFirst().orElseThrow();
        assertEquals("new_val", newlyAdded.getString("value"));
    }
}
