package com.spiraleyes.fhirviewer.server.smart;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Registers this application as the handler for {@code fhirviewer://} URLs.
 *
 * <p>An EHR starts a real SMART EHR launch by opening
 * {@code fhirviewer://launch?iss=...&launch=...}. The operating system routes that link
 * to whichever program is registered for the scheme, and that program starts this
 * application with the link as its argument. This class performs that per-user
 * registration:</p>
 *
 * <ul>
 *   <li><b>Windows</b>: writes {@code HKCU\Software\Classes\fhirviewer} through
 *       {@code reg add}, so no administrator rights are needed.</li>
 *   <li><b>Linux</b>: writes a {@code .desktop} file under
 *       {@code ~/.local/share/applications} and asks {@code xdg-mime} to make it the
 *       default for {@code x-scheme-handler/fhirviewer}.</li>
 *   <li><b>macOS</b>: a URL scheme has to be declared in the application bundle's
 *       {@code Info.plist}; this class reports that instead of pretending to register.</li>
 * </ul>
 *
 * <p>All inputs are injectable (operating system name, home directory, launch command and
 * command runner) so the registration can be tested without changing the real machine's
 * registry or desktop files.</p>
 */
public final class SmartLaunchHandlerRegistrar {

    /** The desktop file name used on Linux. */
    static final String DESKTOP_FILE = "fhirviewer-launch-handler.desktop";

    /** The main class a source/classpath launch starts. */
    private static final String LAUNCHER_CLASS = "com.spiraleyes.fhirviewer.Launcher";

    /** What happened when registration or removal was attempted. */
    public record Result(boolean registered, String message) {
    }

    /** Runs one external command and returns its exit code. */
    @FunctionalInterface
    interface CommandRunner {
        int run(List<String> command) throws IOException;
    }

    private final String osName;
    private final Path home;
    private final List<String> launchCommand;
    private final CommandRunner runner;

    /** Registers the application running on this machine. */
    public SmartLaunchHandlerRegistrar() {
        this(System.getProperty("os.name", ""),
                Path.of(System.getProperty("user.home", ".")),
                defaultLaunchCommand(),
                SmartLaunchHandlerRegistrar::runProcess);
    }

    /** A registrar with explicit inputs, for tests. */
    SmartLaunchHandlerRegistrar(String osName, Path home, List<String> launchCommand,
            CommandRunner runner) {
        this.osName = osName == null ? "" : osName;
        this.home = Objects.requireNonNull(home, "home");
        this.launchCommand = List.copyOf(Objects.requireNonNull(launchCommand, "launchCommand"));
        this.runner = Objects.requireNonNull(runner, "runner");
    }

    /** True when this operating system can be registered automatically. */
    public boolean isSupported() {
        return platform() != Platform.MAC;
    }

    /**
     * Registers {@code fhirviewer://} for the current user.
     *
     * @return whether it worked, and a message for the user
     */
    public Result register() {
        return switch (platform()) {
            case WINDOWS -> registerWindows();
            case LINUX -> registerLinux();
            case MAC -> new Result(false,
                    "On macOS the fhirviewer:// scheme must be declared in the application "
                            + "bundle's Info.plist (CFBundleURLTypes). It cannot be registered "
                            + "at run time. Add the scheme to the bundle, or open the launch "
                            + "workbench and type the launch parameter.");
        };
    }

    /**
     * Removes the per-user registration.
     *
     * @return whether it worked, and a message for the user
     */
    public Result unregister() {
        return switch (platform()) {
            case WINDOWS -> {
                try {
                    for (String key : WindowsKeys.ALL) {
                        int exit = runner.run(List.of("reg", "delete", key, "/f"));
                        if (exit != 0) {
                            yield new Result(false,
                                    "Windows refused to remove the fhirviewer:// launch handler "
                                            + "(reg exit " + exit + ").");
                        }
                    }
                    yield new Result(true, "Removed the fhirviewer:// launch handler.");
                } catch (IOException e) {
                    yield new Result(false,
                            "The fhirviewer:// launch handler could not be removed: "
                                    + firstLine(e.getMessage()));
                }
            }
            case LINUX -> {
                Path file = desktopFile();
                try {
                    boolean deleted = Files.deleteIfExists(file);
                    yield new Result(true, deleted
                            ? "Removed the fhirviewer:// launch handler."
                            : "No fhirviewer:// launch handler was registered.");
                } catch (IOException e) {
                    yield new Result(false,
                            "The fhirviewer:// launch handler could not be removed: "
                                    + firstLine(e.getMessage()));
                }
            }
            case MAC -> register();
        };
    }

    // -- Windows --------------------------------------------------------------

    private Result registerWindows() {
        String command = windowsCommand(launchCommand);
        try {
            List<List<String>> edits = List.of(
                    List.of("reg", "add", WindowsKeys.ROOT, "/ve", "/d",
                            "URL:FHIRViewer SMART Launch", "/f"),
                    List.of("reg", "add", WindowsKeys.ROOT, "/v", "URL Protocol", "/d", "", "/f"),
                    List.of("reg", "add", WindowsKeys.COMMAND, "/ve", "/d", command, "/f"));
            for (List<String> edit : edits) {
                int exit = runner.run(edit);
                if (exit != 0) {
                    return new Result(false,
                            "Windows refused the fhirviewer:// handler registration (reg exit "
                                    + exit + ").");
                }
            }
        } catch (IOException e) {
            return new Result(false,
                    "The fhirviewer:// launch handler could not be registered: "
                            + firstLine(e.getMessage()));
        }
        return new Result(true,
                "Registered fhirviewer:// for this user. An EHR can now open "
                        + "fhirviewer://launch?iss=...&launch=... to start a launch.");
    }

    /** The Windows registry command value: the launch command plus the URL placeholder. */
    static String windowsCommand(List<String> launchCommand) {
        List<String> parts = new ArrayList<>();
        for (String part : launchCommand) {
            parts.add(quoteWindows(part));
        }
        parts.add(quoteWindows("%1"));
        return String.join(" ", parts);
    }

    private static String quoteWindows(String value) {
        return "\"" + value.replace("\"", "\\\"") + "\"";
    }

    /** Registry paths under HKCU, so registration needs no administrator rights. */
    private static final class WindowsKeys {
        static final String ROOT = "HKCU\\Software\\Classes\\fhirviewer";
        static final String COMMAND = ROOT + "\\shell\\open\\command";
        static final List<String> ALL = List.of(ROOT, COMMAND);
    }

    // -- Linux ----------------------------------------------------------------

    private Result registerLinux() {
        Path file = desktopFile();
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, desktopEntry(launchCommand), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return new Result(false,
                    "The fhirviewer:// launch handler file could not be written: "
                            + firstLine(e.getMessage()));
        }
        try {
            int exit = runner.run(List.of("xdg-mime", "default", DESKTOP_FILE,
                    "x-scheme-handler/fhirviewer"));
            if (exit != 0) {
                return new Result(true,
                        "Wrote " + file + ". The desktop could not be updated automatically; "
                                + "run: xdg-mime default " + DESKTOP_FILE
                                + " x-scheme-handler/fhirviewer");
            }
        } catch (IOException notAvailable) {
            return new Result(true,
                    "Wrote " + file + ". xdg-mime was not found; run: xdg-mime default "
                            + DESKTOP_FILE + " x-scheme-handler/fhirviewer");
        }
        return new Result(true,
                "Registered fhirviewer:// for this user. An EHR can now open "
                        + "fhirviewer://launch?iss=...&launch=... to start a launch.");
    }

    Path desktopFile() {
        return home.resolve(".local/share/applications").resolve(DESKTOP_FILE);
    }

    /** The .desktop file content, with the launch command as its Exec line. */
    static String desktopEntry(List<String> launchCommand) {
        List<String> exec = new ArrayList<>();
        for (String part : launchCommand) {
            exec.add(quoteDesktop(part));
        }
        exec.add("%u");
        return "[Desktop Entry]\n"
                + "Type=Application\n"
                + "Name=FHIRViewer SMART Launch\n"
                + "Exec=" + String.join(" ", exec) + "\n"
                + "MimeType=x-scheme-handler/" + SmartLaunchLink.SCHEME + ";\n"
                + "NoDisplay=true\n"
                + "Terminal=false\n";
    }

    private static String quoteDesktop(String value) {
        String escaped = value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("$", "\\$")
                .replace("`", "\\`")
                .replace("%", "%%");
        return "\"" + escaped + "\"";
    }

    // -- Shared ---------------------------------------------------------------

    private Platform platform() {
        String name = osName.toLowerCase(Locale.ROOT);
        if (name.contains("win")) {
            return Platform.WINDOWS;
        }
        if (name.contains("mac") || name.contains("darwin")) {
            return Platform.MAC;
        }
        return Platform.LINUX;
    }

    private enum Platform {
        WINDOWS, LINUX, MAC
    }

    /**
     * The command that starts this application again when the operating system opens a link.
     *
     * <p>In a packaged image the launcher executable is used. In a development run the same
     * JDK and class path start {@link #LAUNCHER_CLASS}, which handles the link the same
     * way.</p>
     */
    static List<String> defaultLaunchCommand() {
        String packaged = System.getProperty("jpackage.app-path");
        if (packaged != null && !packaged.isBlank()) {
            return List.of(packaged.trim());
        }
        // jpackage parents the JVM to its launcher on Windows, where the property above may
        // be absent. A parent process named like the application is the packaged launcher.
        try {
            java.util.Optional<ProcessHandle> parent = ProcessHandle.current().parent();
            if (parent.isPresent()) {
                java.util.Optional<String[]> args = parent.get().info().arguments();
                String[] parentArgs = args.orElse(null);
                if (parentArgs != null && parentArgs.length > 0
                        && parentArgs[0].toLowerCase(Locale.ROOT).contains("fhirviewer")
                        && parentArgs[0].toLowerCase(Locale.ROOT).endsWith(".exe")) {
                    return List.of(parentArgs[0]);
                }
            }
        } catch (RuntimeException ignored) {
            // Process inspection is best effort; fall back to the development command.
        }
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT)
                .contains("win");
        Path java = Path.of(System.getProperty("java.home", "."), "bin",
                windows ? "java.exe" : "java");
        String classpath = System.getProperty("java.class.path", "");
        List<String> command = new ArrayList<>();
        command.add(java.toString());
        if (!classpath.isBlank()) {
            command.add("-cp");
            command.add(classpath);
        }
        command.add(LAUNCHER_CLASS);
        return List.copyOf(command);
    }

    private static int runProcess(List<String> command) throws IOException {
        Process process = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
        try {
            return process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new IOException("The command was interrupted.", e);
        }
    }

    private static String firstLine(String message) {
        if (message == null || message.isBlank()) {
            return "an unknown error";
        }
        int at = message.indexOf('\n');
        return (at < 0 ? message : message.substring(0, at)).trim();
    }
}
