package com.spiraleyes.fhirviewer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.spiraleyes.fhirviewer.server.smart.SmartAuthorizationSession;
import com.spiraleyes.fhirviewer.server.smart.SmartLaunchConfig;
import com.spiraleyes.fhirviewer.server.smart.SmartLaunchMode;
import com.spiraleyes.fhirviewer.server.smart.SmartLaunchStore;
import com.spiraleyes.fhirviewer.server.smart.SmartSessionHolder;
import com.spiraleyes.fhirviewer.server.smart.SmartTokenResponse;

import javafx.application.Platform;
import javafx.scene.control.PasswordField;

/**
 * Drives the SMART Launch Workbench on a real JavaFX toolkit, the way
 * {@link ServerUiSmokeTest} drives the server screens.
 *
 * <p>What is asserted here is the honest behaviour Phase 01 promises: the workbench builds,
 * configurations survive a save and a delete, Validate says out loud that no server was
 * contacted, the mode-specific rows swap with the mode, there is no client-secret field
 * anywhere, and Discover and Authorize stay disabled until their phases exist. A handler
 * wired to the wrong button is invisible to any other kind of test - which is exactly how
 * the original server add dialog shipped completely dead while its tests passed.</p>
 *
 * <p>Skipped automatically when no display is available, so a headless build does not start
 * failing on a toolkit it cannot have.</p>
 */
class SmartLaunchWorkbenchUiTest {

    private static final CountDownLatch STARTED = new CountDownLatch(1);
    private static final AtomicReference<Throwable> TOOLKIT_FAILURE = new AtomicReference<>();

    @TempDir
    Path tempDir;

    private SmartLaunchStore store;

    @BeforeAll
    static void startToolkit() throws InterruptedException {
        if (GraphicsEnvironment.isHeadless()) {
            return;
        }
        try {
            Platform.startup(() -> {
                Platform.setImplicitExit(false);
                STARTED.countDown();
            });
            STARTED.await(30, TimeUnit.SECONDS);
        } catch (IllegalStateException alreadyStarted) {
            // Another test class - ServerUiSmokeTest - already started the toolkit in this
            // JVM. Usable, not a failure.
            Platform.runLater(() -> Platform.setImplicitExit(false));
            STARTED.countDown();
        } catch (Throwable toolkitProblem) {
            // Recorded rather than thrown: an unavailable toolkit must skip the test, not
            // fail it. A real defect in the screens still fails the tests below.
            TOOLKIT_FAILURE.set(toolkitProblem);
        }
    }

    @BeforeEach
    void setUp() {
        requireToolkit();
        store = new SmartLaunchStore(tempDir.resolve("smart-launches.properties"));
    }

    /** Skips the test when there is no usable toolkit, rather than failing it. */
    private static void requireToolkit() {
        org.junit.jupiter.api.Assumptions.assumeFalse(
                GraphicsEnvironment.isHeadless(), "No display available for the JavaFX toolkit.");
        org.junit.jupiter.api.Assumptions.assumeTrue(TOOLKIT_FAILURE.get() == null,
                "The JavaFX toolkit did not start: " + TOOLKIT_FAILURE.get());
    }

    @Test
    @DisplayName("The Workbench Guide button targets the session and Log out section")
    void guideButtonTargetsSessionSection() throws Exception {
        AtomicReference<String> guide = new AtomicReference<>();
        AtomicReference<String> anchor = new AtomicReference<>();
        runOnFxThread(() -> {
            SmartLaunchDialog dialog = new SmartLaunchDialog(store);
            dialog.setGuideOpener((name, target) -> {
                guide.set(name);
                anchor.set(target);
            });
            dialog.guideButton().fire();
        });
        assertEquals("smart", guide.get());
        assertEquals("#log-out-and-start-again", anchor.get());
    }

    @Test
    @DisplayName("The workbench builds, and Authorize waits for a usable discovery")
    void workbenchBuildsAndFutureActionsStayDisabled() throws Exception {
        runOnFxThread(() -> {
            SmartLaunchDialog dialog = new SmartLaunchDialog(store);
            // Discover is live; Authorize needs a successful Discover behind
            // it, so it starts disabled with no endpoints to send anywhere.
            assertFalse(dialog.discoverButton().isDisabled(),
                    "Discover is implemented: it must be pressable");
            assertTrue(dialog.authorizeButton().isDisabled(),
                    "Authorize needs discovery endpoints first");
            assertNotNull(dialog.validateButton(), "Validate is live: it only reads the form");
            assertTrue(dialog.statusText().contains("Nothing has"),
                    "the workbench must open saying no launch has happened: "
                            + dialog.statusText());
            assertTrue(dialog.sessionPane().displayText().contains("No session"),
                    "the Session panel must say no session exists yet");
            dialog.close();
        });
    }
    @Test
    @DisplayName("Saving writes a launch the store returns on the next open")
    void savePersistsAndReloads() throws Exception {
        runOnFxThread(() -> {
            SmartLaunchDialog dialog = new SmartLaunchDialog(store);
            dialog.form().nameField().setText("Clinic");
            dialog.form().issuerField().setText("https://example.org/fhir");
            dialog.form().clientIdField().setText("public-client");
            dialog.saveButton().fire();
            assertTrue(dialog.statusText().startsWith("Saved Clinic"),
                    "the status line must say what was saved: " + dialog.statusText());
            dialog.close();
        });

        List<SmartLaunchConfig> read = store.read();
        assertEquals(1, read.size(), "Save must reach the store or the launch is gone "
                + "on restart - the exact defect that kills server features silently");
        assertEquals("Clinic", read.get(0).name());
        assertEquals("https://example.org/fhir", read.get(0).issuer());
        assertEquals("public-client", read.get(0).clientId());
    }

    @Test
    @DisplayName("Delete removes the launch from the list and from the file")
    void deleteRemovesFromListAndFile() throws Exception {
        SmartLaunchConfig doomed = SmartLaunchConfig.builder()
                .id("doomed-id")
                .name("Doomed")
                .issuer("https://gone.example.org/fhir")
                .clientId("client-x")
                .build();
        store.write(List.of(doomed), "Doomed");

        runOnFxThread(() -> {
            SmartLaunchDialog dialog = new SmartLaunchDialog(store);
            dialog.configBox().getSelectionModel().select("Doomed");
            dialog.deleteButton().fire();
            assertTrue(dialog.statusText().startsWith("Removed Doomed"),
                    "the status line must report the delete: " + dialog.statusText());
            dialog.close();
        });

        assertTrue(store.read().isEmpty(), "the deleted launch must not survive in the file");
    }

    @Test
    @DisplayName("Validate says a launch is complete - and that no server was contacted")
    void validateIsHonestAboutWhatItChecked() throws Exception {
        runOnFxThread(() -> {
            SmartLaunchDialog dialog = new SmartLaunchDialog(store);
            dialog.form().nameField().setText("Clinic");
            dialog.form().issuerField().setText("https://example.org/fhir");
            dialog.form().clientIdField().setText("public-client");
            dialog.validateButton().fire();
            assertTrue(dialog.statusText().contains("No server has been contacted"),
                    "Validate must not imply the server agreed to anything: "
                            + dialog.statusText());

            // Now a form missing everything but the name.
            dialog.newButton().fire();
            dialog.form().nameField().setText("Hollow");
            dialog.validateButton().fire();
            assertTrue(dialog.statusText().contains("iss"),
                    "Validate must name what is missing: " + dialog.statusText());
            dialog.close();
        });
    }
    @Test
    @DisplayName("The mode-specific rows follow the selected launch mode")
    void modeSwitchesShowOnlyTheRelevantRows() throws Exception {
        runOnFxThread(() -> {
            SmartLaunchFormPanel form = new SmartLaunchFormPanel();
            assertTrue(form.showsAudience(), "a standalone launch sends an audience");
            assertFalse(form.showsLaunchParameter(),
                    "a standalone launch has no EHR launch parameter to show");

            form.modeBox().getSelectionModel().select(SmartLaunchMode.EHR_LAUNCH);
            assertTrue(form.showsLaunchParameter(),
                    "an EHR launch must show where the launch parameter goes");
            assertFalse(form.showsAudience(),
                    "an EHR launch gets its server from iss; the audience row would invite "
                            + "the wrong half of the form to be filled in");
        });
    }

    @Test
    @DisplayName("The form round-trips a launch through load and toConfig")
    void formRoundTripsALaunch() throws Exception {
        AtomicReference<SmartLaunchConfig> result = new AtomicReference<>();
        runOnFxThread(() -> {
            SmartLaunchConfig original = SmartLaunchConfig.builder()
                    .id("round-id")
                    .name("Round trip")
                    .issuer("https://round.example.org/fhir")
                    .mode(SmartLaunchMode.EHR_LAUNCH)
                    .clientId("client-r")
                    .redirectUri("http://localhost:8080/callback")
                    .scopes("openid patient/*.read")
                    .launchParameter("launch-1")
                    .authorizationParameters("kc_idp_hint=corporate\nlogin_hint=someone")
                    .forceLogin(true)
                    .build();

            SmartLaunchFormPanel form = new SmartLaunchFormPanel();
            form.load(original);
            result.set(form.toConfig(original));
        });

        SmartLaunchConfig back = result.get();
        assertNotNull(back);
        assertEquals("round-id", back.id(), "editing must keep the identity of the "
                + "configuration being edited or its stored block is orphaned");
        assertEquals("Round trip", back.name());
        assertEquals("https://round.example.org/fhir", back.issuer());
        assertEquals(SmartLaunchMode.EHR_LAUNCH, back.mode());
        assertEquals("client-r", back.clientId());
        assertEquals("http://localhost:8080/callback", back.redirectUri());
        assertEquals("openid patient/*.read", back.scopes());
        assertEquals("launch-1", back.launchParameter());
        assertEquals("kc_idp_hint=corporate\nlogin_hint=someone", back.authorizationParameters());
        assertTrue(back.forceLogin());
    }

    @Test
    @DisplayName("There is no client-secret field anywhere in the workbench")
    void noPasswordFieldExists() throws Exception {
        runOnFxThread(() -> {
            SmartLaunchDialog dialog = new SmartLaunchDialog(store);
            for (javafx.scene.control.Control control : dialog.form().fields()) {
                assertFalse(control instanceof PasswordField,
                        "a desktop SMART client is public: it has no secret to type, and a "
                                + "field asking for one would be a lie about the protocol");
            }
            dialog.close();
        });
    }

    @Test
    @DisplayName("Discovery fills the Capabilities panel with what the server advertises")
    void discoveryFillsTheCapabilitiesPanel() throws Exception {
        StubServer server = new StubServer();
        server.start();
        try {
            String base = server.baseUrl();
            server.answerWith(200, "application/json", """
                    {
                      "issuer": "__BASE__",
                      "authorization_endpoint": "http://127.0.0.1/authorize",
                      "token_endpoint": "http://127.0.0.1/token",
                      "capabilities": ["launch-standalone", "client-public"],
                      "grant_types_supported": ["authorization_code"],
                      "scopes_supported": ["openid", "launch/patient"],
                      "code_challenge_methods_supported": ["S256"]
                    }
                    """.replace("__BASE__", base));

            AtomicReference<SmartLaunchDialog> shown = new AtomicReference<>();
            runOnFxThread(() -> {
                SmartLaunchDialog dialog = new SmartLaunchDialog(store);
                dialog.form().issuerField().setText(base);
                dialog.discoverButton().fire();
                shown.set(dialog);
            });

            String status = waitForDiscovery(shown.get());
            assertTrue(status.contains("Discovered"),
                    "the status must say what was learned: " + status);
            assertTrue(status.contains("can be launched against"),
                    "a conformant loopback document is usable: " + status);
            assertEquals("/fhir/.well-known/smart-configuration", server.lastPath(),
                    "discovery anchors the well-known path at the FHIR base, path and all");
            runOnFxThread(() -> {
                String display = shown.get().capabilitiesPane().displayText();
                assertTrue(display.contains("launch-standalone"),
                        "capabilities must reach the panel: " + display);
                assertTrue(display.contains("S256"),
                        "the PKCE methods must reach the panel: " + display);
                assertTrue(display.contains("authorize"),
                        "the endpoints must reach the panel: " + display);
            });
            runOnFxThread(shown.get()::close);
        } finally {
            server.stop();
        }
    }

    @Test
    @DisplayName("An EHR launch link fills a new EHR launch and starts discovery")
    void ehrLaunchLinkPrefillsAndDiscovers() throws Exception {
        StubServer server = new StubServer();
        server.start();
        try {
            String base = server.baseUrl();
            server.answerWith(200, "application/json", """
                    {
                      "issuer": "__BASE__",
                      "authorization_endpoint": "http://127.0.0.1/authorize",
                      "token_endpoint": "http://127.0.0.1/token",
                      "capabilities": ["launch-ehr", "launch-standalone", "client-public"],
                      "grant_types_supported": ["authorization_code"],
                      "code_challenge_methods_supported": ["S256"]
                    }
                    """.replace("__BASE__", base));

            // A saved EHR launch for the same issuer holds the client registration. The
            // link must reuse it so the user does not retype the client id and scopes.
            SmartLaunchConfig template = SmartLaunchConfig.builder()
                    .id("template-id")
                    .name("Ward")
                    .issuer(base)
                    .mode(SmartLaunchMode.EHR_LAUNCH)
                    .clientId("ehr-public-client")
                    .scopes("launch/patient patient/*.read")
                    .build();
            store.write(List.of(template), null);
            List<SmartLaunchConfig> savedBefore = store.read();

            com.spiraleyes.fhirviewer.server.smart.SmartLaunchLink link =
                    com.spiraleyes.fhirviewer.server.smart.SmartLaunchLink.parse(
                            com.spiraleyes.fhirviewer.server.smart.SmartLaunchLink.format(
                                    base, "ctx+token/1"));
            AtomicReference<SmartLaunchDialog> shown = new AtomicReference<>();
            runOnFxThread(() -> {
                SmartLaunchDialog dialog = new SmartLaunchDialog(store);
                dialog.startEhrLaunch(link);
                shown.set(dialog);
            });

            String status = waitForDiscovery(shown.get());
            assertTrue(status.contains("Discovered"),
                    "the link must trigger discovery: " + status);
            runOnFxThread(() -> {
                SmartLaunchDialog dialog = shown.get();
                assertEquals(SmartLaunchMode.EHR_LAUNCH, dialog.form().mode(),
                        "a launch link always means an EHR launch");
                assertEquals(base, dialog.form().issuerField().getText(),
                        "the issuer must come from the link");
                assertEquals("ctx+token/1", dialog.form().launchField().getText(),
                        "the launch token must be preserved exactly");
                assertEquals("EHR launch - 127.0.0.1", dialog.form().nameField().getText(),
                        "the new launch is named after the issuer host");
                assertEquals("ehr-public-client", dialog.form().clientIdField().getText(),
                        "the client id is reused from a saved EHR launch for the same issuer");
                assertEquals("launch/patient patient/*.read",
                        dialog.form().scopesField().getText());
                assertNull(dialog.form().selectedConfig(),
                        "the link creates an unsaved configuration and never overwrites a saved one");
                assertTrue(savedBefore.size() == 1 && "Ward".equals(savedBefore.get(0).name()),
                        "the saved template must be untouched");
                dialog.close();
            });
        } finally {
            server.stop();
        }
    }

    @Test
    @DisplayName("The session dashboard counts down and Refresh token renews a refreshable session")
    void sessionDashboardCountsDownAndRefreshes() throws Exception {
        AtomicReference<SmartSessionPane> paneRef = new AtomicReference<>();
        AtomicReference<java.util.concurrent.atomic.AtomicInteger> buttonCalls =
                new AtomicReference<>(new java.util.concurrent.atomic.AtomicInteger());
        AtomicReference<SmartAuthorizationSession> sessionRef = new AtomicReference<>();
        String base = "https://smart.example.org/fhir";
        runOnFxThread(() -> {
            SmartSessionPane pane = new SmartSessionPane();
            pane.setOnRefresh(() -> buttonCalls.get().incrementAndGet());
            SmartAuthorizationSession refreshable = new SmartAuthorizationSession(base,
                    new SmartTokenResponse("tok-1", "Bearer", 125L, "patient/*.read",
                            "pat-1", null, null, "ref-1"),
                    null, "https://smart.example.org/token", "public-client");
            SmartAuthorizationSession noRefresh = new SmartAuthorizationSession(base,
                    new SmartTokenResponse("tok-2", "Bearer", 125L, "patient/*.read",
                            "pat-1", null, null, null),
                    null, "https://smart.example.org/token", "public-client");

            pane.show(refreshable);
            assertTrue(pane.countdownText().matches("\\d\\d:\\d\\d remaining"),
                    "the dashboard must show a live mm:ss countdown: " + pane.countdownText());
            assertTrue(pane.displayText().contains("Token lifetime"), pane.displayText());
            assertTrue(pane.displayText().contains("Expires at"), pane.displayText());
            assertFalse(pane.refreshButton().isDisabled(),
                    "a refreshable session must offer manual renewal");
            pane.refreshButton().fire();
            assertEquals(1, buttonCalls.get().get(),
                    "Refresh token must call the supplied renewal action, not do network on the FX thread");

            pane.show(noRefresh);
            assertTrue(pane.refreshButton().isDisabled(),
                    "a session without a refresh token has nothing to renew with");
            assertTrue(pane.displayText().contains("No refresh token was issued"),
                    pane.displayText());

            pane.show(refreshable);
            paneRef.set(pane);
            sessionRef.set(refreshable);
        });
        try {
            String first = paneRef.get().countdownText();
            long deadline = System.currentTimeMillis() + 4_000;
            String later = first;
            while (System.currentTimeMillis() < deadline && later.equals(first)) {
                Thread.sleep(150);
                AtomicReference<String> text = new AtomicReference<>();
                runOnFxThread(() -> text.set(paneRef.get().countdownText()));
                later = text.get();
            }
            assertFalse(later.equals(first),
                    "the countdown must tick without user action: stayed at " + first);
        } finally {
            runOnFxThread(() -> {
                paneRef.get().showNothingYet();
                assertTrue(paneRef.get().countdownText().contains("No access token"),
                        paneRef.get().countdownText());
                assertTrue(paneRef.get().refreshButton().isDisabled(),
                        "with no session there is nothing to renew");
            });
        }
    }

    @Test
    @DisplayName("The scope picker lists supported scopes in groups and returns the ticked ones")
    void scopePickerSelection() throws Exception {
        runOnFxThread(() -> {
            SmartScopePickerDialog picker = new SmartScopePickerDialog(
                    List.of("launch/patient", "patient/*.read", "openid", "offline_access"),
                    "launch/patient openid custom/old");
            assertEquals(List.of("launch/patient", "patient/*.read", "openid",
                    "offline_access", "custom/old"), picker.offeredScopes(),
                    "the picker offers server scopes by group, then unlisted current scopes");
            assertEquals(List.of("launch/patient", "openid", "custom/old"),
                    picker.selectedScopes(), "current scopes start ticked");
            assertTrue(picker.checkBox("launch/patient").isSelected());
            assertFalse(picker.checkBox("patient/*.read").isSelected());

            picker.checkBox("patient/*.read").setSelected(true);
            picker.checkBox("openid").setSelected(false);
            picker.checkBox("custom/old").setSelected(false);
            picker.customField().setText("patient/Observation.write");
            picker.addButton().fire();

            assertEquals(List.of("launch/patient", "patient/*.read",
                    "patient/Observation.write"), picker.selectedScopes(),
                    "ticked server scopes plus a custom scope are returned in display order");
            assertEquals(6, picker.offeredScopes().size());
            assertTrue(picker.checkBox("patient/Observation.write").isSelected());

            picker.addCustomScope("openid");
            assertTrue(picker.checkBox("openid").isSelected(),
                    "adding an already offered scope ticks it instead of duplicating it");
            assertEquals(6, picker.offeredScopes().size(), "no duplicate checkbox is created");
            picker.close();
        });
    }

    @Test
    @DisplayName("Choose scopes enables after Discover, merges choices and warns about unlisted ones")
    void scopePickerEnablesAfterDiscoverAndAddsChosenScopes() throws Exception {
        StubServer server = new StubServer();
        server.start();
        try {
            String base = server.baseUrl();
            server.answerWith(200, "application/json", """
                    {
                      "issuer": "__BASE__",
                      "authorization_endpoint": "http://127.0.0.1/authorize",
                      "token_endpoint": "http://127.0.0.1/token",
                      "capabilities": ["launch-standalone", "client-public"],
                      "grant_types_supported": ["authorization_code"],
                      "scopes_supported": ["launch/patient", "patient/*.read", "openid",
                        "fhirUser", "offline_access"],
                      "code_challenge_methods_supported": ["S256"]
                    }
                    """.replace("__BASE__", base));

            AtomicReference<SmartLaunchDialog> shown = new AtomicReference<>();
            runOnFxThread(() -> {
                SmartLaunchDialog dialog = new SmartLaunchDialog(store);
                dialog.form().issuerField().setText(base);
                dialog.form().scopesField().setText("launch/patient");
                assertTrue(dialog.form().chooseScopesButton().isDisabled(),
                        "the picker needs a discovery first");
                dialog.discoverButton().fire();
                shown.set(dialog);
            });

            String status = waitForDiscovery(shown.get());
            assertTrue(status.contains("Discovered"), status);
            runOnFxThread(() -> {
                SmartLaunchDialog dialog = shown.get();
                assertFalse(dialog.form().chooseScopesButton().isDisabled(),
                        "Choose scopes enables after a usable discovery");
                dialog.form().nameField().setText("Scope test");
                dialog.form().clientIdField().setText("scope-client");
                dialog.applyScopes(List.of("patient/*.read", "launch/patient",
                        "patient/Observation.write"));
                assertEquals("launch/patient patient/*.read patient/Observation.write",
                        dialog.form().scopesField().getText(),
                        "chosen scopes merge after existing ones without duplicates");
                assertTrue(dialog.hasVisibleScopeWarnings(),
                        "warnings need a visible area of their own");
                assertTrue(dialog.scopeWarningsText().contains("Not listed"),
                        "an unlisted scope must produce a warning: " + dialog.scopeWarningsText());
                assertTrue(dialog.scopeWarningsText().contains("patient/Observation.write"),
                        "the warning must name the scope: " + dialog.scopeWarningsText());
                assertTrue(dialog.statusText().contains("Scopes updated"),
                        "the status line reports the action: " + dialog.statusText());
                assertFalse(dialog.statusText().contains("Not listed"),
                        "warnings must stay out of the status line: " + dialog.statusText());

                dialog.form().scopesField().setText("");
                dialog.form().modeBox().getSelectionModel().select(SmartLaunchMode.EHR_LAUNCH);
                assertTrue(dialog.scopeWarningsText().contains("no launch context scope"),
                        "switching to EHR launch without a launch scope warns: "
                                + dialog.scopeWarningsText());

                dialog.form().launchField().setText("launch-1");
                dialog.form().scopesField().setText("launch/patient patient/Observation.write");
                dialog.validateButton().fire();
                assertTrue(dialog.statusText().contains("looks complete"),
                        "Validate reports its own result: " + dialog.statusText());
                assertFalse(dialog.statusText().contains("Not listed"),
                        "Validate must not move warnings into the status line: "
                                + dialog.statusText());
                assertTrue(dialog.hasVisibleScopeWarnings(),
                        "warnings must remain readable after Validate");
                assertTrue(dialog.scopeWarningsText().contains("patient/Observation.write"),
                        "Validate must keep the warning: " + dialog.scopeWarningsText());

                dialog.form().scopesField().setText("launch/patient");
                assertFalse(dialog.hasVisibleScopeWarnings(),
                        "the area hides when no warning applies: " + dialog.scopeWarningsText());
                dialog.close();
            });
        } finally {
            server.stop();
        }
    }

    @Test
    @DisplayName("Discovery with credentials in its issuer leaves Authorize disabled")
    void issuerCredentialsLeaveAuthorizeDisabled() throws Exception {
        StubServer server = new StubServer();
        server.start();
        try {
            String base = server.baseUrl();
            server.answerWith(200, "application/json", """
                    {
                      "issuer": "https://user:secret@example.org/fhir",
                      "authorization_endpoint": "__BASE__/authorize",
                      "token_endpoint": "__BASE__/token",
                      "capabilities": ["launch-standalone", "client-public"],
                      "grant_types_supported": ["authorization_code"],
                      "code_challenge_methods_supported": ["S256"]
                    }
                    """.replace("__BASE__", base));

            AtomicReference<SmartLaunchDialog> shown = new AtomicReference<>();
            runOnFxThread(() -> {
                SmartLaunchDialog dialog = new SmartLaunchDialog(store);
                dialog.form().issuerField().setText(base);
                dialog.discoverButton().fire();
                shown.set(dialog);
            });

            String status = waitForDiscovery(shown.get());
            assertTrue(status.contains("issuer") && status.contains("user name or password"),
                    "the status must name the issuer credential problem: " + status);
            runOnFxThread(() -> {
                SmartLaunchDialog dialog = shown.get();
                assertTrue(dialog.authorizeButton().isDisabled(),
                        "Authorize must use the usability check that rejects issuer credentials");
                assertTrue(dialog.form().chooseScopesButton().isDisabled(),
                        "scope choices also need a usable discovery document");
                dialog.close();
            });
        } finally {
            server.stop();
        }
    }

    @Test
    @DisplayName("A server with no SMART configuration gets a diagnosis, not a crash")
    void nonSmartServerGetsADiagnosis() throws Exception {
        StubServer server = new StubServer();
        server.start();
        try {
            server.answerWith(404, "text/plain", "Not Found");

            AtomicReference<SmartLaunchDialog> shown = new AtomicReference<>();
            runOnFxThread(() -> {
                SmartLaunchDialog dialog = new SmartLaunchDialog(store);
                dialog.form().issuerField().setText(server.baseUrl());
                dialog.discoverButton().fire();
                shown.set(dialog);
            });

            String status = waitForDiscovery(shown.get());
            assertTrue(status.contains("does not publish a SMART configuration"),
                    "the user must be told the server is not SMART: " + status);
            runOnFxThread(() -> {
                String display = shown.get().capabilitiesPane().displayText();
                assertTrue(display.contains("does not publish a SMART configuration"),
                        "the failure must reach the panel too: " + display);
            });
            runOnFxThread(shown.get()::close);
        } finally {
            server.stop();
        }
    }

    @Test
    @DisplayName("Authorize enables after discovery and completes against stub endpoints")
    void authorizeCompletesAgainstStubs() throws Exception {
        StubServer discovery = new StubServer();
        discovery.start();
        com.sun.net.httpserver.HttpServer auth = null;
        try {
            auth = com.sun.net.httpserver.HttpServer.create(
                    new java.net.InetSocketAddress("127.0.0.1", 0), 0);
            String tokenBase = "http://127.0.0.1:" + auth.getAddress().getPort();
            auth.createContext("/token", exchange -> {
                byte[] request;
                try (java.io.InputStream in = exchange.getRequestBody()) {
                    request = in.readAllBytes();
                }
                String form = new String(request, java.nio.charset.StandardCharsets.UTF_8);
                String answer;
                int status;
                if (form.contains("grant_type=authorization_code")
                        && form.contains("code_verifier=")
                        && !form.contains("client_secret")) {
                    status = 200;
                    answer = "{\"access_token\": \"stub-access-token\","
                            + " \"token_type\": \"Bearer\", \"expires_in\": 3600,"
                            + " \"scope\": \"launch/patient patient/*.read\","
                            + " \"patient\": \"stub-patient\","
                            + " \"refresh_token\": \"stub-refresh-1\"}";
                } else if (form.contains("grant_type=refresh_token")
                        && form.contains("refresh_token=stub-refresh-1")
                        && form.contains("client_id=stub-client")
                        && !form.contains("client_secret")) {
                    status = 200;
                    answer = "{\"access_token\": \"stub-access-token-2\","
                            + " \"token_type\": \"Bearer\", \"expires_in\": 3600,"
                            + " \"scope\": \"launch/patient patient/*.read\","
                            + " \"patient\": \"stub-patient\","
                            + " \"refresh_token\": \"stub-refresh-2\"}";
                } else {
                    status = 400;
                    answer = "{\"error\":\"invalid_request\"}";
                }
                byte[] bytes = answer.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                try (java.io.OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            });
            auth.createContext("/authorize", exchange -> {
                String query = exchange.getRequestURI().getRawQuery();
                String state = "";
                String redirect = "";
                for (String pair : query.split("&")) {
                    int at = pair.indexOf('=');
                    String name = at < 0 ? pair : pair.substring(0, at);
                    String value = at < 0 ? "" : pair.substring(at + 1);
                    if (name.equals("state")) {
                        state = value;
                    } else if (name.equals("redirect_uri")) {
                        redirect = java.net.URLDecoder.decode(
                                value, java.nio.charset.StandardCharsets.UTF_8);
                    }
                }
                exchange.getResponseHeaders().set("Location",
                        redirect + "?code=stub-code&state=" + state);
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
            });
            auth.start();
            String fhirBase = discovery.baseUrl();
            discovery.answerWith(200, "application/json", """
                    {
                      "issuer": "__AUTH__",
                      "authorization_endpoint": "__AUTH__/authorize",
                      "token_endpoint": "__AUTH__/token",
                      "capabilities": ["launch-standalone", "client-public"],
                      "grant_types_supported": ["authorization_code"],
                      "code_challenge_methods_supported": ["S256"]
                    }
                    """.replace("__AUTH__", tokenBase));

            com.spiraleyes.fhirviewer.server.smart.BrowserLauncher following = url -> {
                try {
                    java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
                            .connectTimeout(java.time.Duration.ofSeconds(10))
                            .followRedirects(java.net.http.HttpClient.Redirect.ALWAYS)
                            .build();
                    client.send(java.net.http.HttpRequest.newBuilder(url)
                                    .timeout(java.time.Duration.ofSeconds(10)).GET().build(),
                            java.net.http.HttpResponse.BodyHandlers.discarding());
                } catch (Exception e) {
                    return new com.spiraleyes.fhirviewer.server.smart.BrowserLauncher
                            .LaunchResult.Unavailable("stub browser failed");
                }
                return new com.spiraleyes.fhirviewer.server.smart.BrowserLauncher
                        .LaunchResult.Opened();
            };
            com.spiraleyes.fhirviewer.server.smart.SmartAuthorizationFlow flow =
                    new com.spiraleyes.fhirviewer.server.smart.SmartAuthorizationFlow(
                            following,
                            new com.spiraleyes.fhirviewer.server.smart
                                    .SmartTokenExchangeService(
                                            java.time.Duration.ofSeconds(10),
                                            java.time.Duration.ofSeconds(10)),
                            new com.spiraleyes.fhirviewer.server.smart.SmartJwksFetcher(
                                    java.time.Duration.ofSeconds(10),
                                    java.time.Duration.ofSeconds(10)));

            SmartSessionHolder sessionHolder = new SmartSessionHolder();
            AtomicReference<SmartLaunchDialog> shown = new AtomicReference<>();
            runOnFxThread(() -> {
                SmartLaunchDialog dialog = new SmartLaunchDialog(store,
                        new com.spiraleyes.fhirviewer.server.smart.SmartDiscoveryService(
                                java.time.Duration.ofSeconds(10),
                                java.time.Duration.ofSeconds(10)),
                        following, flow, sessionHolder);
                dialog.form().issuerField().setText(fhirBase);
                dialog.form().clientIdField().setText("stub-client");
                dialog.form().scopesField().setText(
                        "launch/patient patient/*.read offline_access");
                dialog.form().nameField().setText("Stub patient");
                dialog.discoverButton().fire();
                shown.set(dialog);
            });

            String discovered = waitForDiscovery(shown.get());
            assertTrue(discovered.contains("Discovered"), "discovery must succeed: " + discovered);
            runOnFxThread(() -> {
                assertFalse(shown.get().authorizeButton().isDisabled(),
                        "Authorize enables after a usable discovery");
                shown.get().authorizeButton().fire();
            });

            String settled = waitForStatus(shown.get(), "Waiting for the browser", 30_000);
            assertTrue(settled.contains("Access token received"),
                    "the stub grant must become a session: " + settled);
            assertFalse(settled.contains("stub-access-token"),
                    "the status must never carry the token: " + settled);
            runOnFxThread(() -> {
                assertNotNull(shown.get().session(), "a session must exist after Authorize");
                assertEquals("stub-patient", shown.get().session().patient());
                assertEquals("stub-access-token", shown.get().session().accessToken());
                assertTrue(sessionHolder.api().isSessionActive(),
                        "the session must be published to the Scripting Console");
                assertEquals("stub-patient", sessionHolder.api().launchPatientId());
                assertFalse(shown.get().logoutButton().isDisabled(),
                        "a live session must offer Log out");
                String display = shown.get().sessionPane().displayText();
                assertTrue(display.contains("stub-patient"),
                        "patient context must reach the panel: " + display);
                assertFalse(display.contains("stub-access-token"),
                        "the token must never reach the panel: " + display);
                assertTrue(display.contains("Token lifetime"), display);
                assertTrue(display.contains("Scopes requested"), display);
                assertTrue(display.contains("launch/patient patient/*.read offline_access"),
                        "the requested scopes must be shown: " + display);
                assertTrue(display.contains("Not granted"), display);
                assertTrue(display.contains("offline_access"),
                        "a requested scope the server did not grant must be named: " + display);
                assertTrue(shown.get().sessionPane().countdownText()
                                .matches("\\d\\d:\\d\\d remaining"),
                        "the dashboard must show the countdown: "
                                + shown.get().sessionPane().countdownText());
                assertFalse(shown.get().sessionPane().refreshButton().isDisabled(),
                        "a refresh token was issued, so manual renewal must be offered");
                shown.get().sessionPane().refreshButton().fire();
            });
            String refreshed = waitForStatus(shown.get(), "Refreshing the access token", 30_000);
            assertTrue(refreshed.contains("Access token refreshed"),
                    "the status must report the renewed token: " + refreshed);
            runOnFxThread(() -> {
                SmartLaunchDialog dialog = shown.get();
                assertEquals("stub-access-token-2", dialog.session().accessToken(),
                        "Refresh token must replace the access token with the renewed one");
                assertEquals("stub-refresh-2", dialog.session().refreshToken().orElseThrow(),
                        "a rotated refresh token must replace the spent one");
                assertFalse(dialog.sessionPane().refreshButton().isDisabled(),
                        "the renewed session can be renewed again");
                assertFalse(dialog.sessionPane().displayText().contains("stub-access-token-2"),
                        "the renewed token must never reach the panel");
            });
            runOnFxThread(() -> {
                shown.get().logoutButton().fire();
                assertTrue(shown.get().sessionPane().displayText().contains("No session"),
                        "logout must reset the panel");
                assertTrue(shown.get().resourcePane().displayText().contains("No session"),
                        "logout must reset the resource panel");
                assertTrue(shown.get().logoutButton().isDisabled(),
                        "Log out disables when there is no session");
                assertFalse(sessionHolder.api().isSessionActive(),
                        "logout must clear the published session");
                shown.get().close();
            });
        } finally {
            discovery.stop();
            if (auth != null) {
                auth.stop(0);
            }
        }
    }

    /**
     * Waits for a discovery started in the workbench to settle.
     *
     * <p>Discovery runs on a background daemon thread and its callback lands on the FX
     * thread, so the test thread can only poll — reading nodes directly would race it.
     * Gives up after fifteen seconds, the same order as the service's own deadline.</p>
     *
     * @return the settled status text
     */
    private static String waitForDiscovery(SmartLaunchDialog dialog) throws Exception {
        long deadline = System.currentTimeMillis() + 15_000;
        AtomicReference<String> status = new AtomicReference<>("");
        while (System.currentTimeMillis() < deadline) {
            runOnFxThread(() -> status.set(dialog.statusText()));
            if (!status.get().contains("Discovering from")) {
                return status.get();
            }
            Thread.sleep(100);
        }
        return status.get();
    }

    /**
     * Waits until the workbench stops saying {@code waitingText}, then
     * returns the settled status.
     */
    private static String waitForStatus(SmartLaunchDialog dialog, String waitingText,
            long timeoutMillis) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        AtomicReference<String> status = new AtomicReference<>("");
        while (System.currentTimeMillis() < deadline) {
            runOnFxThread(() -> status.set(dialog.statusText()));
            if (!status.get().contains(waitingText)) {
                return status.get();
            }
            Thread.sleep(100);
        }
        return status.get();
    }

    /** Runs an action on the JavaFX thread and waits for it, so a throw is not swallowed. */
    private static void runOnFxThread(Runnable action) throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                action.run();
            } catch (Throwable problem) {
                failure.set(problem);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS), "The JavaFX thread did not respond.");
        if (failure.get() != null) {
            throw new AssertionError("Driving the SMART workbench failed: " + failure.get(),
                    failure.get());
        }
    }
}
