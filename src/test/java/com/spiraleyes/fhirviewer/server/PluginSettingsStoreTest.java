package com.spiraleyes.fhirviewer.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Properties;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests the settings store contract that the plugin manager dialog calls.
 *
 * <p>The dialog could not open at all for a while because it was written against an API
 * that did not exist: a {@code saveAnonymous} method, and a {@code save} with the plugin
 * id as its first argument. Nothing caught that at build time, so these tests pin the
 * real signatures and the anonymous/credential round trips the dialog depends on.</p>
 */
public class PluginSettingsStoreTest {

    private static final String FIRELY = FirelyPlugin.PLUGIN_ID;
    private static final String URL = "https://firely.example.com/fhir";

    @Test
    @DisplayName("Anonymous settings save with save(settings, \"\") and store no secret")
    void anonymousSettingsRoundTrip() throws Exception {
        Path file = tempSettings();
        PluginSettingsStore store = new PluginSettingsStore(file);

        store.save(new PluginSettings(FIRELY, URL, "", null), "");

        PluginSettings read = store.read(FIRELY);
        assertEquals(URL, read.baseUrl());
        // The store normalizes a blank user name to null rather than storing an empty string.
        assertNull(read.userName());
        assertNull(read.password(), "an anonymous save must not store a secret");
    }

    @Test
    @DisplayName("Credentials round-trip through the passphrase and decrypt back")
    void credentialsRoundTrip() throws Exception {
        Path file = tempSettings();
        PluginSettingsStore store = new PluginSettingsStore(file);

        store.save(new PluginSettings(FIRELY, URL, "alice", "s3cret"), "pass phrase");
        store.save(new PluginSettings(SmileCdrPlugin.PLUGIN_ID, URL, "bob", "hunter2"), "pass phrase");

        // At rest the secret is ciphertext, not the plaintext.
        PluginSettings locked = store.read(FIRELY);
        assertFalse("s3cret".equals(locked.password()), "the password must not be stored in clear");

        PluginSettings unlocked = store.unlock(FIRELY, "pass phrase");
        assertEquals("alice", unlocked.userName());
        assertEquals("s3cret", unlocked.password());
        assertEquals("bob", store.unlock(SmileCdrPlugin.PLUGIN_ID, "pass phrase").userName());
    }

    @Test
    @DisplayName("Saving anonymously after a password removes the stored secret")
    void anonymousSaveClearsAPreviousPassword() throws Exception {
        Path file = tempSettings();
        PluginSettingsStore store = new PluginSettingsStore(file);

        store.save(new PluginSettings(FIRELY, URL, "alice", "s3cret"), "pass phrase");
        assertTrue(store.read(FIRELY).password() != null);

        // This is the exact call the dialog makes when the user clears the password field.
        store.save(new PluginSettings(FIRELY, URL, "alice", null), "");

        assertNull(store.read(FIRELY).password(),
                "going back to anonymous must remove the previously stored password");
        assertEquals(URL, store.read(FIRELY).baseUrl(), "the URL should survive");
        assertEquals("alice", store.read(FIRELY).userName(), "the user name should survive");
    }

    @Test
    @DisplayName("The wrong passphrase fails instead of returning garbage")
    void wrongPassphraseIsRejected() throws Exception {
        Path file = tempSettings();
        PluginSettingsStore store = new PluginSettingsStore(file);
        store.save(new PluginSettings(FIRELY, URL, "alice", "s3cret"), "right");

        assertThrows(SecretBoxException.class, () -> store.unlock(FIRELY, "wrong"));
    }

    @Test
    @DisplayName("A stored password only decrypts for the entry it was saved under")
    void storedPasswordIsBoundToItsEntry() throws Exception {
        Path file = tempSettings();
        PluginSettingsStore store = new PluginSettingsStore(file);
        FhirServerConfiguration first = ServerDefinition.named("First", URL).build();
        FhirServerConfiguration second = ServerDefinition.named("Second", URL).build();
        store.save(new PluginSettings(FIRELY, URL, "alice", "s3cret",
                first.credentialKey()), "pass phrase");
        store.save(new PluginSettings(FIRELY, URL, "bob", "hunter2",
                second.credentialKey()), "pass phrase");

        assertTrue(Files.readString(file).contains("v2$"),
                "new values must be bound to their entry");
        Properties properties = new Properties();
        try (Reader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            properties.load(in);
        }
        String firstSecret = properties.getProperty(first.credentialKey() + ".password");
        properties.setProperty(second.credentialKey() + ".password", firstSecret);
        try (Writer out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            properties.store(out, null);
        }

        assertThrows(SecretBoxException.class,
                () -> store.unlockForServer(second, "pass phrase"),
                "a ciphertext moved to another entry must not decrypt there");
        assertEquals("s3cret", store.unlockForServer(first, "pass phrase").password(),
                "the entry it was saved under still decrypts");
    }

    @Test
    @DisplayName("A password saved in the older unbound format still decrypts")
    void legacyV1PasswordStillDecrypts() throws Exception {
        Path file = tempSettings();
        Properties properties = new Properties();
        properties.setProperty(FIRELY + ".baseUrl", URL);
        properties.setProperty(FIRELY + ".userName", "alice");
        properties.setProperty(FIRELY + ".password", legacyV1("pass phrase", "old-secret"));
        try (Writer out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            properties.store(out, null);
        }

        PluginSettingsStore store = new PluginSettingsStore(file);
        assertEquals("old-secret", store.unlock(FIRELY, "pass phrase").password(),
                "an existing v1 value must keep working after the upgrade");
    }

    /** Builds a v1 value the way the older SecretBox did, without the entry binding. */
    private static String legacyV1(String passphrase, String secret) throws Exception {
        byte[] salt = new byte[16];
        byte[] iv = new byte[12];
        java.security.SecureRandom random = new java.security.SecureRandom();
        random.nextBytes(salt);
        random.nextBytes(iv);
        javax.crypto.spec.PBEKeySpec spec =
                new javax.crypto.spec.PBEKeySpec(passphrase.toCharArray(), salt, 210_000, 256);
        byte[] derived;
        try {
            derived = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
        }
        javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,
                new javax.crypto.spec.SecretKeySpec(derived, "AES"),
                new javax.crypto.spec.GCMParameterSpec(128, iv));
        byte[] ciphertext = cipher.doFinal(secret.getBytes(StandardCharsets.UTF_8));
        Base64.Encoder base64 = Base64.getEncoder();
        return "v1$" + base64.encodeToString(salt) + '$' + base64.encodeToString(iv) + '$'
                + base64.encodeToString(ciphertext);
    }

    @Test
    @DisplayName("Load-on-start and remove work per plugin")
    void loadOnStartAndRemove() throws Exception {
        Path file = tempSettings();
        PluginSettingsStore store = new PluginSettingsStore(file);

        assertFalse(store.loadsOnStart(FIRELY), "a new plugin defaults to not loading on start");
        store.setLoadsOnStart(FIRELY, true);
        assertTrue(store.loadsOnStart(FIRELY));
        assertTrue(store.exists());

        store.remove(FIRELY);
        assertNull(store.read(FIRELY), "remove should delete the settings");
        // Regression: the load-on-start flag used to survive remove(), which left the id in
        // the file and made the plugin reappear as an empty entry.
        assertFalse(store.loadsOnStart(FIRELY), "the load-on-start flag must be removed too");
        assertTrue(store.readAll().isEmpty(), "no keys should remain for the removed plugin");
    }

    @Test
    @DisplayName("The saved auth kind round-trips and is inferred for legacy entries")
    void authKindRoundTrips() throws Exception {
        Path file = tempSettings();
        PluginSettingsStore store = new PluginSettingsStore(file);

        store.save(new PluginSettings(FIRELY, URL, "alice", "s3cret",
                FIRELY, ServerAuthKind.BASIC), "pass phrase");
        assertEquals(ServerAuthKind.BASIC, store.read(FIRELY).authKind(),
                "the saved choice must come back so the form can prefill it");

        store.save(new PluginSettings(SmileCdrPlugin.PLUGIN_ID, URL, null, "tok-123",
                SmileCdrPlugin.PLUGIN_ID, ServerAuthKind.BEARER), "pass phrase");
        assertEquals(ServerAuthKind.BEARER,
                store.read(SmileCdrPlugin.PLUGIN_ID).authKind());

        // Entries written before the kind existed carry no key: inference keeps them
        // working. A token alone means bearer; a user name (Basic is the only kind that
        // pairs one with a secret) means Basic. Appended to the file rather than replacing
        // it, so the round-trips above stay in place.
        java.util.Properties legacy = new java.util.Properties();
        try (java.io.Reader in = java.nio.file.Files.newBufferedReader(file,
                java.nio.charset.StandardCharsets.UTF_8)) {
            legacy.load(in);
        }
        legacy.setProperty("legacy.password", "tok-abc");
        try (java.io.Writer out = java.nio.file.Files.newBufferedWriter(file,
                java.nio.charset.StandardCharsets.UTF_8)) {
            legacy.store(out, null);
        }
        assertEquals(ServerAuthKind.BEARER, store.readAll().get("legacy").authKind(),
                "a token with no user name must read back as bearer");
    }

    @Test
    @DisplayName("Load-on-start provisions a missing server once, never duplicates")
    void loadOnStartProvisionsServers() throws Exception {
        Path file = tempSettings();
        PluginSettingsStore store = new PluginSettingsStore(file);
        store.save(new PluginSettings(FIRELY, URL, "alice", "s3cret",
                FIRELY, ServerAuthKind.BASIC), "pass phrase");
        store.setLoadsOnStart(FIRELY, true);

        FhirServerManager manager = new FhirServerManager();
        FhirServerPluginRegistry registry = new FhirServerPluginRegistry();
        FirelyPlugin firely = new FirelyPlugin();
        registry.register(firely);

        assertEquals(1, StartupServers.provision(manager, registry.plugins(), store),
                "a flagged plugin with no server must gain one");
        assertEquals(1, manager.servers().size());
        assertEquals(URL, manager.servers().get(0).baseUrl());
        assertEquals(FIRELY, manager.servers().get(0).pluginId());

        assertEquals(0, StartupServers.provision(manager, registry.plugins(), store),
                "a second start must not duplicate the server");
    }

    @Test
    @DisplayName("A saved password is not used after the server URL changes")
    void passwordDoesNotFollowAChangedServerUrl() throws Exception {
        Path file = tempSettings();
        PluginSettingsStore store = new PluginSettingsStore(file);
        FhirServerConfiguration original = ServerDefinition.named("Canned", URL).build();
        String key = original.credentialKey();
        store.save(new PluginSettings(FIRELY, URL, "alice", "s3cret", key), "pass phrase");

        PluginSettings same = store.readForServer(original);
        assertEquals("alice", same.userName());
        assertEquals(URL, same.baseUrl());

        FhirServerConfiguration moved = ServerDefinition.named("Moved",
                "https://other.example.com/fhir").id(key).build();
        assertEquals(key, moved.credentialKey(), "the key stays the same after a URL edit");
        assertNull(store.readForServer(moved),
                "a saved password must not follow the server to another URL");
        assertNull(store.unlockForServer(moved, "pass phrase"),
                "the password must not be decrypted for a server at another URL");
        assertEquals("alice", store.readForServer(original).userName(),
                "the original server keeps its settings");
    }

    @TempDir
    Path tempDir;

    private Path tempSettings() {
        return tempDir.resolve("plugin-settings.properties");
    }

    @Test
    @DisplayName("A missing settings file reads as empty rather than failing")
    void missingFileIsEmpty() throws IOException {
        PluginSettingsStore store = new PluginSettingsStore(tempDir.resolve("absent.properties"));
        assertFalse(store.exists());
        assertTrue(store.readAll().isEmpty());
        assertNull(store.read(FIRELY));
    }
}
