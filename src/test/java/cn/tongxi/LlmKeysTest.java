package cn.tongxi;

import org.junit.jupiter.api.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Pins the rules that keep visitor-supplied credentials safe and short-lived. */
class LlmKeysTest {

    @AfterEach void cleanup() { LlmKeys.clear(); }

    @Test void acceptsPublicHttpsKey() {
        var o = LlmKeys.parse("sk-abc123", "https://api.deepseek.com", "deepseek-flash", "ai");
        assertNotNull(o);
        assertEquals("sk-abc123", o.key());
        assertEquals("https://api.deepseek.com", o.baseUrl());
        assertEquals("ai", o.mode());
        LlmKeys.set(o);
        assertTrue(LlmKeys.active());
    }

    @Test void demoModeNeedsNoKey() {
        var o = LlmKeys.parse(null, "", "", "demo");
        assertNotNull(o);
        assertEquals("demo", o.mode());
        LlmKeys.set(o);
        assertFalse(LlmKeys.active());
        assertEquals("demo", LlmKeys.apply(base()).mode());
    }

    @Test void absentKeyInAiModeIsNotAnOverride() {
        assertNull(LlmKeys.parse("", "https://api.deepseek.com", "m", null));
        assertEquals("ai",LlmKeys.parse("   ", "https://api.deepseek.com", "m", "ai").mode());
        assertFalse(LlmKeys.active());
    }

    @Test void rejectsMalformedKeys() {
        assertThrows(ResponseStatusException.class, () -> LlmKeys.parse("sk abc", "", "", "ai"));
        assertThrows(ResponseStatusException.class, () -> LlmKeys.parse("sk\nabc", "", "", "ai"));
        assertThrows(ResponseStatusException.class, () -> LlmKeys.parse("k".repeat(2049), "", "", "ai"));
        assertThrows(ResponseStatusException.class, () -> LlmKeys.parse("sk-abc", "", "", "offline"));
    }

    /** Plain HTTP would expose the key on the wire even when the page itself is HTTPS. */
    @Test void rejectsPlainHttpBase() {
        assertThrows(ResponseStatusException.class, () -> LlmKeys.parse("sk-abc", "http://api.deepseek.com", "m", "ai"));
    }

    /** Header-supplied base URLs must never point the server at its own VPC. */
    @Test void rejectsInternalAddresses() {
        for (String base : new String[]{
                "https://127.0.0.1", "https://localhost", "https://10.0.0.5", "https://192.168.0.199",
                "https://172.16.3.4", "https://169.254.169.254", "https://100.64.1.1", "https://[::1]",
                "https://printer.local", "https://metadata.internal"}) {
            assertThrows(ResponseStatusException.class, () -> LlmKeys.parse("sk-abc", base, "m", "ai"), base);
        }
    }

    @Test void rejectsBaseWithPathOrCredentials() {
        assertThrows(ResponseStatusException.class, () -> LlmKeys.parse("sk-abc", "https://api.deepseek.com/chat/completions", "m", "ai"));
        assertThrows(ResponseStatusException.class, () -> LlmKeys.parse("sk-abc", "https://user:pw@api.deepseek.com", "m", "ai"));
        assertThrows(ResponseStatusException.class, () -> LlmKeys.parse("sk-abc", "https://api.deepseek.com?x=1", "m", "ai"));
    }

    @Test void visitorKeyOverridesInstanceConfiguration() {
        LlmKeys.set(LlmKeys.parse("sk-visitor", "https://api.example.com", "custom-model", "ai"));
        var s = LlmKeys.apply(base());
        assertEquals("sk-visitor", s.key());
        assertEquals("https://api.example.com", s.baseUrl());
        assertEquals("custom-model", s.model());
        assertEquals("ai", s.mode());
    }

    @Test void fallsBackToInstanceWhenNoHeaderKey() {
        assertEquals("server-key", LlmKeys.apply(base()).key());
        LlmKeys.set(LlmKeys.parse(null, "", "", "demo"));
        assertEquals("demo", LlmKeys.apply(base()).mode());
    }

    @Test void credentialsDoNotLeakAcrossThreads() throws Exception {
        LlmKeys.set(LlmKeys.parse("sk-visitor", "https://api.example.com", "m", "ai"));
        var other = new java.util.concurrent.atomic.AtomicReference<String>();
        Thread t = new Thread(() -> other.set(LlmKeys.apply(base()).key()));
        t.start();
        t.join();
        assertEquals("server-key", other.get(), "ThreadLocal must not carry a visitor key into another request thread");
    }

    @Test void emptyBaseKeepsInstanceDefault() {
        LlmKeys.set(LlmKeys.parse("sk-visitor", "", "", "ai"));
        assertEquals("https://api.deepseek.com", LlmKeys.apply(base()).baseUrl());
    }

    private static ApiSettings.Snapshot base() {
        return new ApiSettings.Snapshot("ai", "https://api.deepseek.com", "deepseek-flash", "server-key", 60, Map.of());
    }
}
