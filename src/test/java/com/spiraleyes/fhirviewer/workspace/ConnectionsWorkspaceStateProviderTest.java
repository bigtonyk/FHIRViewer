package com.spiraleyes.fhirviewer.workspace;

import com.spiraleyes.fhirviewer.server.FhirServerConfiguration;
import com.spiraleyes.fhirviewer.server.FhirServerManager;
import com.spiraleyes.fhirviewer.server.FhirServerPluginRegistry;
import com.spiraleyes.fhirviewer.server.ServerDefinition;
import com.spiraleyes.fhirviewer.server.StandardFhirRestPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ConnectionsWorkspaceStateProviderTest {

    @Test
    void providerIdIsConnections() {
        assertEquals("connections", new ConnectionsWorkspaceStateProvider().providerId());
    }

    @Test
    void captureWithNullManagerReturnsEmptyMap() {
        ConnectionsWorkspaceStateProvider p = new ConnectionsWorkspaceStateProvider(null, null);
        Object snap = p.capture();
        assertTrue(snap instanceof Map);
        assertTrue(((Map<?, ?>) snap).isEmpty());
    }

    @Test
    void captureExcludesSecretsAndIncludesSafeFields() {
        FhirServerManager manager = new FhirServerManager();
        ServerDefinition def = ServerDefinition.named("Test Server", "https://example.org/fhir")
                .pluginId(StandardFhirRestPlugin.PLUGIN_ID)
                .timeoutMillis(5000)
                .build();
        manager.add(def);

        FhirServerPluginRegistry registry = new FhirServerPluginRegistry();
        registry.register(new StandardFhirRestPlugin());

        ConnectionsWorkspaceStateProvider p = new ConnectionsWorkspaceStateProvider(manager, registry);
        Object snap = p.capture();
        assertTrue(snap instanceof Map);
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) snap;
        assertEquals(1, out.size());

        @SuppressWarnings("unchecked")
        Map<String, Object> entry = (Map<String, Object>) out.get("Test Server");
        assertNotNull(entry);
        assertEquals("Test Server", entry.get("name"));
        assertEquals("https://example.org/fhir", entry.get("baseUrl"));
        assertEquals("R4", entry.get("fhirVersion"));
        assertEquals(StandardFhirRestPlugin.PLUGIN_ID, entry.get("pluginId"));
        assertEquals(5000, entry.get("timeoutMillis"));
        // No password/token/secret fields present
        assertFalse(entry.containsKey("password"));
        assertFalse(entry.containsKey("token"));
        assertFalse(entry.containsKey("secret"));
    }

    @Test
    void extraHeadersDropSecretLikeNames() {
        Map<String, String> safe = ConnectionsWorkspaceStateProvider.safeExtraHeaders(Map.of(
                "Accept", "application/fhir+json",
                "X-Custom", "kept",
                "Authorization", "Bearer secret",
                "X-Api-Key", "key-value",
                "X-Vendor-Token", "token-value",
                "Ocp-Apim-Subscription-Key", "subscription-key"));
        assertEquals(Map.of("Accept", "application/fhir+json", "X-Custom", "kept"), safe,
                "a header that could carry a credential must not reach a workspace archive");
    }

    @Test
    void captureWithMissingPluginStillReturnsServerData() {
        FhirServerManager manager = new FhirServerManager();
        ServerDefinition def = ServerDefinition.named("Orphaned", "https://gone.example.org/fhir")
                .pluginId("missing-plugin")
                .build();
        manager.add(def);

        ConnectionsWorkspaceStateProvider p = new ConnectionsWorkspaceStateProvider(manager, new FhirServerPluginRegistry());
        Object snap = p.capture();
        assertTrue(snap instanceof Map);
        assertFalse(((Map<?, ?>) snap).isEmpty());
    }

    @Test
    void restoreSkipsAServerWhosePluginIsMissing() {
        FhirServerManager manager = new FhirServerManager();
        FhirServerPluginRegistry registry = new FhirServerPluginRegistry(); // empty: no plugins registered

        Map<String, Object> entry = new java.util.LinkedHashMap<>();
        entry.put("name", "Ghost Server");
        entry.put("baseUrl", "https://ghost.example.org/fhir");
        entry.put("pluginId", "missing-plugin");

        Map<String, Object> snap = new java.util.LinkedHashMap<>();
        snap.put("Ghost Server", entry);

        ConnectionsWorkspaceStateProvider p = new ConnectionsWorkspaceStateProvider(manager, registry);
        p.restore(snap);

        assertTrue(manager.servers().isEmpty(),
                "a server with no plugin cannot answer a request, so it is not added");
    }

    @Test
    void restoreAddsAServerThatIsNotConfigured() {
        FhirServerManager manager = new FhirServerManager();
        FhirServerPluginRegistry registry = new FhirServerPluginRegistry();
        registry.register(new StandardFhirRestPlugin());

        Map<String, Object> entry = new java.util.LinkedHashMap<>();
        entry.put("id", "archived-id");
        entry.put("name", "Archived Server");
        entry.put("baseUrl", "https://archived.example.org/fhir");
        entry.put("fhirVersion", "R4");
        entry.put("pluginId", StandardFhirRestPlugin.PLUGIN_ID);
        entry.put("timeoutMillis", 5000);
        entry.put("writeProtected", true);

        new ConnectionsWorkspaceStateProvider(manager, registry)
                .restore(Map.of("Archived Server", entry));

        assertEquals(1, manager.servers().size());
        FhirServerConfiguration restored = manager.servers().get(0);
        assertEquals("Archived Server", restored.name());
        assertEquals("https://archived.example.org/fhir", restored.baseUrl());
        // An archive must not choose a credential key: it could point a saved password at
        // another host. The restored server gets a fresh id.
        org.junit.jupiter.api.Assertions.assertNotEquals("archived-id", restored.credentialKey(),
                "a restored server must not reuse an archived credential key");
        assertEquals(5000, restored.timeoutMillis());
        assertTrue(restored.writeProtected(), "the read-only flag must survive the restore");
    }

    @Test
    void restoreLeavesAnAlreadyConfiguredServerAlone() {
        FhirServerManager manager = new FhirServerManager();
        manager.add(ServerDefinition.named("Shared", "https://current.example.org/fhir")
                .id("current-id")
                .build());
        FhirServerPluginRegistry registry = new FhirServerPluginRegistry();
        registry.register(new StandardFhirRestPlugin());

        Map<String, Object> entry = new java.util.LinkedHashMap<>();
        entry.put("id", "old-id");
        entry.put("name", "Shared");
        entry.put("baseUrl", "https://old.example.org/fhir");
        entry.put("pluginId", StandardFhirRestPlugin.PLUGIN_ID);

        new ConnectionsWorkspaceStateProvider(manager, registry)
                .restore(Map.of("Shared", entry));

        assertEquals(1, manager.servers().size());
        assertEquals("https://current.example.org/fhir", manager.servers().get(0).baseUrl());
        assertEquals("current-id", manager.servers().get(0).credentialKey());
    }

    @Test
    void restoreWithNullManagerIsNoOp() {
        ConnectionsWorkspaceStateProvider p = new ConnectionsWorkspaceStateProvider(null, null);
        Map<String, Object> snap = new java.util.LinkedHashMap<>();
        p.restore(snap); // should not throw
    }

    @Test
    void restoreWithNonMapIsNoOp() {
        FhirServerManager manager = new FhirServerManager();
        ConnectionsWorkspaceStateProvider p = new ConnectionsWorkspaceStateProvider(manager, null);
        p.restore("not a map"); // should not throw
        assertTrue(manager.servers().isEmpty());
    }
}
