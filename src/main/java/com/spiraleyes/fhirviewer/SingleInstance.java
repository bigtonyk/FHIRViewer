package com.spiraleyes.fhirviewer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.Set;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.spiraleyes.fhirviewer.server.smart.SmartLaunchLink;

/**
 * Lets a running FHIRViewer window receive a start request from a second process, so the
 * application keeps one window by default.
 *
 * <p>A start request is a {@code fhirviewer://} launch link, a file to open, or a plain
 * start that brings the running window to the front. The first instance takes an exclusive
 * lock on {@code ~/.fhirviewer/instance.lock}, listens on a loopback port only, and writes
 * the port and a random per-run token to {@code ~/.fhirviewer/instance}. A later process
 * reads that file, sends the token and request, and exits when the running window accepts
 * it. The lock makes a process that arrives while the first one is still starting wait
 * briefly for that file instead of opening a second window.</p>
 *
 * <p>When the user turns on "Allow multiple windows" in {@link AppPreferences}, a later
 * process does not forward and opens its own window. A stale file or an unreachable port
 * is ignored, so a crashed instance never blocks startup.</p>
 *
 * <p>A launch link carries the EHR launch context token, so it is never logged or echoed
 * in an error message.</p>
 */
public final class SingleInstance implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(SingleInstance.class);

    /** What a second process asks the running window to do. */
    public enum RequestKind {
        /** Open a SMART EHR launch link. */
        LAUNCH,
        /** Open a file by its absolute path. */
        FILE,
        /** Bring the running window to the front. */
        FOCUS
    }

    /**
     * One forwarded start request.
     *
     * @param kind  what to do
     * @param value the link, the absolute file path, or empty for {@link RequestKind#FOCUS}
     */
    public record Request(RequestKind kind, String value) {

        public Request {
            Objects.requireNonNull(kind, "kind");
            value = value == null ? "" : value;
            if (kind != RequestKind.FOCUS && value.isEmpty()) {
                throw new IllegalArgumentException("A " + kind + " request needs a value.");
            }
        }

        public static Request launch(String link) {
            return new Request(RequestKind.LAUNCH, Objects.requireNonNull(link, "link"));
        }

        public static Request file(String absolutePath) {
            return new Request(RequestKind.FILE, Objects.requireNonNull(absolutePath, "absolutePath"));
        }

        public static Request focus() {
            return new Request(RequestKind.FOCUS, "");
        }
    }

    /** Largest message read from or sent to the local listener. */
    private static final int MAX_MESSAGE_BYTES = 16 * 1024;

    /** Largest instance file accepted; it normally holds two short lines. */
    private static final long MAX_INSTANCE_FILE_BYTES = 256;

    /** How long a second process waits to reach the running window. */
    private static final int CONNECT_TIMEOUT_MILLIS = 800;

    /** How long either side waits for the other to answer. */
    private static final int READ_TIMEOUT_MILLIS = 2_000;

    /** How long a later process waits for a first instance that is still starting. */
    private static final long DEFAULT_STARTUP_WAIT_MILLIS = 2_000;

    /** How often the waiting process tries the instance file again. */
    private static final long STARTUP_RETRY_MILLIS = 50;

    private final Path instanceFile;
    private final Consumer<Request> onRequest;
    private final String token = UUID.randomUUID().toString();
    private final AtomicBoolean closed = new AtomicBoolean();
    private ServerSocket serverSocket;
    private FileChannel lockChannel;
    private FileLock fileLock;
    private Thread acceptThread;

    private SingleInstance(Path instanceFile, Consumer<Request> onRequest) {
        this.instanceFile = Objects.requireNonNull(instanceFile, "instanceFile");
        this.onRequest = Objects.requireNonNull(onRequest, "onRequest");
    }

    /** Where the running instance advertises its loopback listener. */
    public static Path defaultInstanceFile() {
        return Path.of(System.getProperty("user.home", "."), ".fhirviewer", "instance");
    }

    /**
     * Starts listening for forwarded requests, using the current user's file.
     *
     * @return the listener, or empty when another window already owns the lock
     */
    public static Optional<SingleInstance> start(Consumer<Request> onRequest) throws IOException {
        return start(defaultInstanceFile(), onRequest);
    }

    /** Starts listening with an explicit instance file, for tests. */
    static Optional<SingleInstance> start(Path instanceFile, Consumer<Request> onRequest)
            throws IOException {
        SingleInstance instance = new SingleInstance(instanceFile, onRequest);
        return instance.open() ? Optional.of(instance) : Optional.empty();
    }

    /**
     * Forwards the start request named by the command line to the running window, when
     * one exists. If "Allow multiple windows" is on, this returns false so the caller
     * starts a new window.
     *
     * @return {@code true} when a running window accepted the request; the caller should
     *         then exit without starting a second window
     */
    public static boolean forwardIfRunning(String[] args) {
        if (new AppPreferences().allowMultipleWindows()) {
            return false;
        }
        return forwardIfRunning(defaultInstanceFile(), args, false,
                DEFAULT_STARTUP_WAIT_MILLIS);
    }

    /** Forwards the request in {@code args}, using an explicit instance file. */
    static boolean forwardIfRunning(Path instanceFile, String[] args) {
        return forwardIfRunning(instanceFile, args, false, DEFAULT_STARTUP_WAIT_MILLIS);
    }

    /** Forwards the request using an explicit wait, for startup-race tests. */
    static boolean forwardIfRunning(Path instanceFile, String[] args, long startupWaitMillis) {
        return forwardIfRunning(instanceFile, args, false, startupWaitMillis);
    }

    /**
     * Forwards the request named by {@code args}. When another instance holds the lock
     * but has not published its address yet, this waits up to
     * {@code startupWaitMillis} for that address, so two quick starts still end in one
     * window.
     *
     * @param allowMultipleWindows when true, do nothing so a new window opens
     */
    static boolean forwardIfRunning(Path instanceFile, String[] args,
            boolean allowMultipleWindows, long startupWaitMillis) {
        if (allowMultipleWindows) {
            return false;
        }
        Request request = requestFromArgs(args);
        if (request == null) {
            return false;
        }
        long deadline = System.nanoTime() + Math.max(0, startupWaitMillis) * 1_000_000L;
        while (true) {
            if (sendToRunning(instanceFile, request)) {
                return true;
            }
            if (!isLockedByAnotherInstance(instanceFile) || System.nanoTime() >= deadline) {
                return false;
            }
            try {
                Thread.sleep(STARTUP_RETRY_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    /**
     * Builds a request from command line arguments. A launch link stays a launch link.
     * A file argument becomes an absolute path so the running window opens the same file
     * even when its working directory differs. No arguments means a plain start.
     *
     * @return the request, or null for an invalid launch link or path, so the caller can
     *         start normally and show the error
     */
    static Request requestFromArgs(String[] args) {
        if (args == null) {
            return Request.focus();
        }
        for (String argument : args) {
            if (argument == null || argument.isBlank()) {
                continue;
            }
            if (SmartLaunchLink.looksLike(argument)) {
                String link = argument.trim();
                if (!isValidLaunchLink(link)) {
                    // Start normally so the workbench can explain why the link is bad.
                    return null;
                }
                return Request.launch(link);
            }
            try {
                Path path = Path.of(argument).toAbsolutePath().normalize();
                return Request.file(path.toString());
            } catch (InvalidPathException invalidPath) {
                return null;
            }
        }
        return Request.focus();
    }

    /**
     * Sends one launch link to the running window named by {@code instanceFile}.
     *
     * @return {@code true} only when the running window accepted the link
     */
    static boolean sendToRunning(Path instanceFile, String link) {
        return isValidLaunchLink(link) && sendToRunning(instanceFile, Request.launch(link));
    }

    /**
     * Sends one request to the running window named by {@code instanceFile}.
     *
     * @return {@code true} only when the running window accepted the request
     */
    static boolean sendToRunning(Path instanceFile, Request request) {
        if (request == null || !isValidRequest(request)) {
            return false;
        }
        InstanceAddress address;
        try {
            address = readAddress(instanceFile);
        } catch (IOException | RuntimeException notRunning) {
            return false;
        }
        if (address == null) {
            return false;
        }
        byte[] message = encodeMessage(address.token(), request).getBytes(StandardCharsets.UTF_8);
        if (message.length > MAX_MESSAGE_BYTES) {
            return false;
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(
                    InetAddress.getLoopbackAddress(), address.port()), CONNECT_TIMEOUT_MILLIS);
            socket.setSoTimeout(READ_TIMEOUT_MILLIS);
            OutputStream out = socket.getOutputStream();
            out.write(message);
            out.flush();
            String reply = readLine(socket.getInputStream(), MAX_MESSAGE_BYTES);
            return "OK".equals(reply);
        } catch (IOException | RuntimeException notReachable) {
            return false;
        }
    }

    /**
     * Takes the per-user lock and, when this process wins it, binds the loopback listener
     * and publishes the port and token.
     *
     * @return {@code false} when another window holds the lock
     */
    private boolean open() throws IOException {
        Path parent = instanceFile.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path lockFile = lockFileFor(instanceFile);
        lockChannel = FileChannel.open(lockFile,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        restrictToOwner(lockFile);
        try {
            fileLock = lockChannel.tryLock();
        } catch (OverlappingFileLockException heldByThisJvm) {
            fileLock = null;
        }
        if (fileLock == null) {
            closeLock();
            return false;
        }
        Path temporary = instanceFile.resolveSibling(instanceFile.getFileName() + ".tmp");
        try {
            serverSocket = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
            String content = serverSocket.getLocalPort() + "\n" + token + "\n";
            Files.writeString(temporary, content, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);
            restrictToOwner(temporary);
            try {
                Files.move(temporary, instanceFile, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException noAtomicMove) {
                Files.move(temporary, instanceFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException failure) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
                // Best effort cleanup.
            }
            if (serverSocket != null) {
                try {
                    serverSocket.close();
                } catch (IOException ignored) {
                    // Best effort cleanup.
                }
                serverSocket = null;
            }
            closeLock();
            throw failure;
        }
        acceptThread = new Thread(this::acceptLoop, "fhirviewer-launch-forwarder");
        acceptThread.setDaemon(true);
        acceptThread.start();
        return true;
    }

    private void acceptLoop() {
        while (!closed.get()) {
            Socket socket;
            try {
                socket = serverSocket.accept();
            } catch (IOException stopped) {
                // The listener socket is closed during shutdown; any other accept error
                // also ends the loop instead of spinning on it.
                return;
            }
            try (Socket connection = socket) {
                handle(connection);
            } catch (IOException ignored) {
                // One failed connection must not stop the listener.
            }
        }
    }

    /** Reads one token-and-request line, validates both and answers OK or NO. */
    private void handle(Socket socket) {
        try {
            socket.setSoTimeout(READ_TIMEOUT_MILLIS);
            String line = readLine(socket.getInputStream(), MAX_MESSAGE_BYTES);
            boolean accepted = false;
            if (line != null) {
                String[] parts = line.split("\t", 3);
                if (parts.length == 3 && sameToken(parts[0])) {
                    Request request = decodeRequest(parts[1], parts[2]);
                    if (request != null) {
                        try {
                            onRequest.accept(request);
                            accepted = true;
                            LOG.info("Accepted a forwarded {} request", request.kind());
                        } catch (RuntimeException refused) {
                            accepted = false;
                            LOG.warn("Refused a forwarded {} request: {}",
                                    request.kind(), refused.getMessage());
                        }
                    } else {
                        LOG.warn("Refused a forwarded request with a bad payload");
                    }
                } else {
                    LOG.warn("Refused a forwarded request with a wrong token or shape");
                }
            }
            OutputStream out = socket.getOutputStream();
            out.write((accepted ? "OK\n" : "NO\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException ignored) {
            // The sender went away or was too slow; nothing was forwarded.
        }
    }

    private static String encodeMessage(String token, Request request) {
        String payload;
        if (request.kind() == RequestKind.FILE) {
            payload = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(request.value().getBytes(StandardCharsets.UTF_8));
        } else {
            payload = request.value();
        }
        return token + "\t" + request.kind().name() + "\t" + payload + "\n";
    }

    private static Request decodeRequest(String kindText, String payload) {
        RequestKind kind;
        try {
            kind = RequestKind.valueOf(kindText);
        } catch (IllegalArgumentException unknown) {
            return null;
        }
        return switch (kind) {
            case LAUNCH -> isValidLaunchLink(payload) ? Request.launch(payload) : null;
            case FILE -> decodeFile(payload);
            case FOCUS -> payload.isEmpty() ? Request.focus() : null;
        };
    }

    private static Request decodeFile(String payload) {
        String value;
        try {
            value = new String(Base64.getUrlDecoder().decode(payload), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException badEncoding) {
            return null;
        }
        if (value.isBlank()) {
            return null;
        }
        try {
            Path path = Path.of(value);
            if (!path.isAbsolute()) {
                return null;
            }
            return Request.file(path.normalize().toString());
        } catch (InvalidPathException invalidPath) {
            return null;
        }
    }

    private static boolean isValidRequest(Request request) {
        return switch (request.kind()) {
            case LAUNCH -> isValidLaunchLink(request.value());
            case FILE -> {
                try {
                    Path path = Path.of(request.value());
                    yield !request.value().isBlank() && path.isAbsolute();
                } catch (InvalidPathException invalidPath) {
                    yield false;
                }
            }
            case FOCUS -> request.value().isEmpty();
        };
    }

    /**
     * True when {@code link} has the launch scheme and the issuer and launch token the
     * workbench needs. A link that fails this check starts the application normally so
     * the user sees the workbench's own explanation.
     */
    private static boolean isValidLaunchLink(String link) {
        if (link == null || !SmartLaunchLink.looksLike(link)) {
            return false;
        }
        try {
            SmartLaunchLink.parse(link);
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private boolean sameToken(String candidate) {
        return MessageDigest.isEqual(candidate.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Stops listening, removes the instance file when it is still ours, and releases the
     * lock. The file goes first so a new process cannot read a dead address while the
     * lock is still held.
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
                // Closing is best effort.
            }
        }
        if (acceptThread != null) {
            acceptThread.interrupt();
        }
        try {
            InstanceAddress current = readAddress(instanceFile);
            if (current != null && current.token().equals(token)) {
                Files.deleteIfExists(instanceFile);
            }
        } catch (IOException | RuntimeException ignored) {
            // A file left behind is harmless: a later start overwrites it.
        }
        closeLock();
    }

    private void closeLock() {
        if (fileLock != null) {
            try {
                fileLock.release();
            } catch (IOException ignored) {
                // Releasing is best effort; closing the channel also releases it.
            }
            fileLock = null;
        }
        if (lockChannel != null) {
            try {
                lockChannel.close();
            } catch (IOException ignored) {
                // Closing is best effort.
            }
            lockChannel = null;
        }
    }

    /**
     * Makes the instance file readable and writable by this user only, where the file system
     * supports POSIX permissions. The file holds the token that authorizes forwarded opens.
     */
    private static void restrictToOwner(Path path) {
        try {
            if (!Files.getFileStore(path).supportsFileAttributeView("posix")) {
                return;
            }
            Set<PosixFilePermission> ownerOnly = PosixFilePermissions.fromString("rw-------");
            Files.setPosixFilePermissions(path, ownerOnly);
        } catch (IOException | RuntimeException ignored) {
            // Best effort: a file system without POSIX permissions keeps its defaults.
        }
    }

    private static Path lockFileFor(Path instanceFile) {
        return instanceFile.resolveSibling(instanceFile.getFileName() + ".lock");
    }

    /** True when another running or starting instance holds the lock file. */
    private static boolean isLockedByAnotherInstance(Path instanceFile) {
        Path lockFile = lockFileFor(instanceFile);
        if (!Files.exists(lockFile)) {
            return false;
        }
        try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.WRITE)) {
            FileLock probe;
            try {
                probe = channel.tryLock();
            } catch (OverlappingFileLockException heldByThisJvm) {
                return true;
            }
            if (probe == null) {
                return true;
            }
            probe.release();
            return false;
        } catch (IOException unreadable) {
            return false;
        }
    }

    private record InstanceAddress(int port, String token) {
    }

    private static InstanceAddress readAddress(Path instanceFile) throws IOException {
        if (!Files.isReadable(instanceFile)
                || Files.size(instanceFile) > MAX_INSTANCE_FILE_BYTES) {
            return null;
        }
        List<String> lines = Files.readAllLines(instanceFile, StandardCharsets.UTF_8);
        if (lines.size() < 2) {
            return null;
        }
        int port;
        try {
            port = Integer.parseInt(lines.get(0).trim());
        } catch (NumberFormatException badPort) {
            return null;
        }
        String value = lines.get(1).trim();
        if (port < 1 || port > 65535 || value.isEmpty()) {
            return null;
        }
        return new InstanceAddress(port, value);
    }

    /** Reads one newline-terminated line, giving up when it passes {@code max} bytes. */
    private static String readLine(InputStream in, int max) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        while (true) {
            int next = in.read();
            if (next < 0 || next == '\n') {
                break;
            }
            if (next == '\r') {
                continue;
            }
            if (buffer.size() >= max) {
                return null;
            }
            buffer.write(next);
        }
        return buffer.toString(StandardCharsets.UTF_8);
    }
}
