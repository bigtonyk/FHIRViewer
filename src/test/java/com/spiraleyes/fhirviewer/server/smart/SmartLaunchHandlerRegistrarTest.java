package com.spiraleyes.fhirviewer.server.smart;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Registers the {@code fhirviewer://} handler without touching the real registry or desktop. */
class SmartLaunchHandlerRegistrarTest {

    @TempDir
    Path home;

    @Test
    @DisplayName("Windows registers the scheme under HKCU with the launch command and %1")
    void registersOnWindows() throws Exception {
        List<List<String>> ran = new ArrayList<>();
        List<String> command = List.of("C:\\Program Files\\FHIRViewer\\FHIRViewer.exe");
        SmartLaunchHandlerRegistrar registrar = new SmartLaunchHandlerRegistrar(
                "Windows 11", home, command, argv -> {
                    ran.add(argv);
                    return 0;
                });

        SmartLaunchHandlerRegistrar.Result result = registrar.register();

        assertTrue(result.registered(), result.message());
        assertEquals(3, ran.size(), "the root key, URL Protocol and command must all be written");
        assertEquals(List.of("reg", "add", "HKCU\\Software\\Classes\\fhirviewer",
                "/ve", "/d", "URL:FHIRViewer SMART Launch", "/f"), ran.get(0));
        assertTrue(ran.get(1).contains("URL Protocol"), "the value must mark the key as a URL handler");
        List<String> commandCall = ran.get(2);
        assertEquals("HKCU\\Software\\Classes\\fhirviewer\\shell\\open\\command", commandCall.get(2));
        String value = commandCall.get(commandCall.indexOf("/d") + 1);
        assertEquals("\"C:\\Program Files\\FHIRViewer\\FHIRViewer.exe\" \"%1\"", value,
                "the registry command must quote the executable and pass the link as %1");
    }

    @Test
    @DisplayName("A development launch command is quoted in full and keeps the class path")
    void windowsCommandQuotesTheWholeLaunchCommand() {
        String value = SmartLaunchHandlerRegistrar.windowsCommand(List.of(
                "C:\\Program Files\\Java\\bin\\java.exe", "-cp",
                "C:\\work\\app\\target\\classes;C:\\work\\app\\target\\lib\\*",
                "com.spiraleyes.fhirviewer.Launcher"));
        assertEquals("\"C:\\Program Files\\Java\\bin\\java.exe\" \"-cp\" "
                        + "\"C:\\work\\app\\target\\classes;C:\\work\\app\\target\\lib\\*\" "
                        + "\"com.spiraleyes.fhirviewer.Launcher\" \"%1\"",
                value);
    }

    @Test
    @DisplayName("A failed registry write is reported as not registered")
    void windowsFailureIsReported() {
        SmartLaunchHandlerRegistrar registrar = new SmartLaunchHandlerRegistrar(
                "Windows 10", home, List.of("FHIRViewer.exe"), argv -> 1);
        SmartLaunchHandlerRegistrar.Result result = registrar.register();
        assertFalse(result.registered());
        assertTrue(result.message().contains("exit 1"), result.message());
    }

    @Test
    @DisplayName("Linux writes a desktop entry for the scheme and selects it with xdg-mime")
    void registersOnLinux() throws Exception {
        List<List<String>> ran = new ArrayList<>();
        List<String> command = List.of("/opt/FHIR Viewer/java", "-cp",
                "/opt/FHIR Viewer/lib/*", "com.spiraleyes.fhirviewer.Launcher");
        SmartLaunchHandlerRegistrar registrar = new SmartLaunchHandlerRegistrar(
                "Linux", home, command, argv -> {
                    ran.add(argv);
                    return 0;
                });

        SmartLaunchHandlerRegistrar.Result result = registrar.register();

        assertTrue(result.registered(), result.message());
        Path desktopFile = home.resolve(".local/share/applications/"
                + SmartLaunchHandlerRegistrar.DESKTOP_FILE);
        assertTrue(Files.isRegularFile(desktopFile), "the desktop entry must be written");
        String content = Files.readString(desktopFile, StandardCharsets.UTF_8);
        assertTrue(content.contains("Exec=\"/opt/FHIR Viewer/java\" \"-cp\""),
                "Exec must quote every argument: " + content);
        assertTrue(content.contains("\"/opt/FHIR Viewer/lib/*\""), content);
        assertTrue(content.contains("\"com.spiraleyes.fhirviewer.Launcher\" %u"), content);
        assertTrue(content.contains("MimeType=x-scheme-handler/fhirviewer;"), content);
        assertEquals(List.of("xdg-mime", "default", SmartLaunchHandlerRegistrar.DESKTOP_FILE,
                "x-scheme-handler/fhirviewer"), ran.get(0),
                "xdg-mime must make the desktop entry the scheme default");
    }

    @Test
    @DisplayName("Linux without xdg-mime still writes the file and gives the manual command")
    void linuxWithoutXdgMimeStillWritesTheFile() throws Exception {
        SmartLaunchHandlerRegistrar registrar = new SmartLaunchHandlerRegistrar(
                "Linux", home, List.of("/opt/fhirviewer/fhirviewer"), argv -> {
                    throw new IOException("Cannot run program \"xdg-mime\"");
                });

        SmartLaunchHandlerRegistrar.Result result = registrar.register();

        assertTrue(result.registered(), result.message());
        assertTrue(result.message().contains("xdg-mime default"), result.message());
        assertTrue(Files.isRegularFile(registrar.desktopFile()));
    }

    @Test
    @DisplayName("The desktop Exec line escapes percent signs and dollar signs")
    void desktopEntryEscapesSpecialCharacters() {
        String entry = SmartLaunchHandlerRegistrar.desktopEntry(
                List.of("/opt/my $app/run", "-Dname=100%"));
        assertTrue(entry.contains("\"/opt/my \\$app/run\" \"-Dname=100%%\" %u"), entry);
    }

    @Test
    @DisplayName("macOS reports that the scheme belongs in the bundle Info.plist")
    void macOsIsReportedAsUnsupported() {
        SmartLaunchHandlerRegistrar registrar = new SmartLaunchHandlerRegistrar(
                "Mac OS X", home, List.of("/Applications/FHIRViewer.app/Contents/MacOS/FHIRViewer"),
                argv -> 0);
        SmartLaunchHandlerRegistrar.Result result = registrar.register();
        assertFalse(result.registered());
        assertTrue(result.message().contains("Info.plist"), result.message());
        assertFalse(registrar.isSupported());
    }

    @Test
    @DisplayName("Unregister removes the desktop entry and deletes the Windows keys")
    void unregisterCleansUp() throws Exception {
        Files.createDirectories(home.resolve(".local/share/applications"));
        Path desktopFile = home.resolve(".local/share/applications/"
                + SmartLaunchHandlerRegistrar.DESKTOP_FILE);
        Files.writeString(desktopFile, "stub");
        SmartLaunchHandlerRegistrar linux = new SmartLaunchHandlerRegistrar(
                "Linux", home, List.of("fhirviewer"), argv -> 0);
        assertTrue(linux.unregister().registered());
        assertFalse(Files.exists(desktopFile));

        List<List<String>> ran = new ArrayList<>();
        SmartLaunchHandlerRegistrar windows = new SmartLaunchHandlerRegistrar(
                "Windows", home, List.of("FHIRViewer.exe"), argv -> {
                    ran.add(argv);
                    return 0;
                });
        assertTrue(windows.unregister().registered());
        assertEquals(2, ran.size());
        assertEquals(List.of("reg", "delete", "HKCU\\Software\\Classes\\fhirviewer", "/f"),
                ran.get(0));
        assertEquals(List.of("reg", "delete",
                "HKCU\\Software\\Classes\\fhirviewer\\shell\\open\\command", "/f"), ran.get(1));
    }

    @Test
    @DisplayName("A Windows unregister failure is reported, not hidden")
    void unregisterFailureIsReported() {
        AtomicInteger calls = new AtomicInteger();
        SmartLaunchHandlerRegistrar windows = new SmartLaunchHandlerRegistrar(
                "Windows", home, List.of("FHIRViewer.exe"), argv -> {
                    calls.incrementAndGet();
                    return 1;
                });
        SmartLaunchHandlerRegistrar.Result result = windows.unregister();
        assertFalse(result.registered());
        assertEquals(1, calls.get());
    }
}
