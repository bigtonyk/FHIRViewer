package com.spiraleyes.fhirviewer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.spiraleyes.fhirviewer.SingleInstance.Request;
import com.spiraleyes.fhirviewer.SingleInstance.RequestKind;

class SingleInstanceTest {

    private static final String LAUNCH_LINK =
            "fhirviewer://launch?iss=https%3A%2F%2Fehr.example%2Ffhir&launch=abc";

    @TempDir
    Path tempDir;

    private Path instanceFile;

    @BeforeEach
    void setUp() {
        instanceFile = tempDir.resolve("instance");
    }

    @Test
    void forwardsLaunchLinkToRunningWindow() throws Exception {
        List<Request> received = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch delivered = new CountDownLatch(1);
        try (SingleInstance running = SingleInstance.start(instanceFile, request -> {
            received.add(request);
            delivered.countDown();
        }).orElseThrow()) {
            assertTrue(Files.exists(instanceFile));
            assertTrue(SingleInstance.forwardIfRunning(instanceFile,
                    new String[] {"  ", LAUNCH_LINK}));
            assertTrue(delivered.await(2, TimeUnit.SECONDS),
                    "the running window should receive the launch link");
            assertEquals(List.of(Request.launch(LAUNCH_LINK)), received);
            assertTrue(Files.exists(instanceFile),
                    "the running window keeps its instance file after forwarding");
        }
    }

    @Test
    void forwardsFileOpenToRunningWindow() throws Exception {
        Path patient = tempDir.resolve("patient.json");
        Files.writeString(patient, "{}", StandardCharsets.UTF_8);
        List<Request> received = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch delivered = new CountDownLatch(1);
        try (SingleInstance running = SingleInstance.start(instanceFile, request -> {
            received.add(request);
            delivered.countDown();
        }).orElseThrow()) {
            assertTrue(SingleInstance.forwardIfRunning(instanceFile,
                    new String[] {patient.toString()}));
            assertTrue(delivered.await(2, TimeUnit.SECONDS),
                    "the running window should receive the file request");
            Request request = received.get(0);
            assertEquals(RequestKind.FILE, request.kind());
            assertEquals(patient.toAbsolutePath().normalize().toString(), request.value());
        }
    }

    @Test
    void forwardsPlainStartAsFocusRequest() throws Exception {
        List<Request> received = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch delivered = new CountDownLatch(1);
        try (SingleInstance running = SingleInstance.start(instanceFile, request -> {
            received.add(request);
            delivered.countDown();
        }).orElseThrow()) {
            assertTrue(SingleInstance.forwardIfRunning(instanceFile, new String[0]));
            assertTrue(delivered.await(2, TimeUnit.SECONDS),
                    "the running window should receive the plain start");
            assertEquals(List.of(Request.focus()), received);
        }
    }

    @Test
    void relativeFileArgumentIsForwardedAsAbsolutePath() {
        Request request = SingleInstance.requestFromArgs(new String[] {"patient.json"});
        assertNotNull(request);
        assertEquals(RequestKind.FILE, request.kind());
        assertEquals(Path.of("patient.json").toAbsolutePath().normalize().toString(),
                request.value());
    }

    @Test
    void allowMultipleWindowsSkipsAllForwarding() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        try (SingleInstance running = SingleInstance.start(instanceFile,
                request -> calls.incrementAndGet()).orElseThrow()) {
            assertFalse(SingleInstance.forwardIfRunning(instanceFile,
                    new String[] {LAUNCH_LINK}, true, 100));
            assertFalse(SingleInstance.forwardIfRunning(instanceFile,
                    new String[] {"C:\\data\\patient.json"}, true, 100));
            assertFalse(SingleInstance.forwardIfRunning(instanceFile, new String[0], true, 100));
            assertEquals(0, calls.get(), "multiple-windows mode must not forward any start");
        }
    }

    @Test
    void forwardsEachLaterLaunchLink() throws Exception {
        List<Request> received = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch delivered = new CountDownLatch(2);
        String secondLink =
                "fhirviewer://launch?iss=https%3A%2F%2Fehr.example%2Ffhir&launch=xyz";
        try (SingleInstance running = SingleInstance.start(instanceFile, request -> {
            received.add(request);
            delivered.countDown();
        }).orElseThrow()) {
            assertTrue(SingleInstance.sendToRunning(instanceFile, LAUNCH_LINK));
            assertTrue(SingleInstance.sendToRunning(instanceFile, secondLink));
            assertTrue(delivered.await(2, TimeUnit.SECONDS));
            assertEquals(List.of(Request.launch(LAUNCH_LINK), Request.launch(secondLink)),
                    received);
        }
    }

    @Test
    void onlyOneInstanceCanOwnTheListener() throws Exception {
        try (SingleInstance running = SingleInstance.start(instanceFile, request -> { })
                .orElseThrow()) {
            assertTrue(SingleInstance.start(instanceFile, request -> { }).isEmpty(),
                    "a second window must not take over the listener or instance file");
            assertTrue(SingleInstance.sendToRunning(instanceFile, LAUNCH_LINK));
        }
        // Once the owner closes and releases the lock, a new instance can take over.
        try (SingleInstance next = SingleInstance.start(instanceFile, request -> { })
                .orElseThrow()) {
            assertTrue(SingleInstance.sendToRunning(instanceFile, LAUNCH_LINK));
        }
    }

    @Test
    void waitsWhileAnotherInstanceIsStillStarting() throws Exception {
        Path lockFile = tempDir.resolve("instance.lock");
        long elapsedMillis;
        try (FileChannel channel = FileChannel.open(lockFile,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock held = channel.lock()) {
            long start = System.nanoTime();
            assertFalse(SingleInstance.forwardIfRunning(instanceFile,
                    new String[] {LAUNCH_LINK}, 150));
            elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        }
        assertTrue(elapsedMillis >= 100,
                "a start that arrives during startup should wait for the first instance");
    }

    @Test
    void doesNotForwardAnInvalidLaunchLink() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        try (SingleInstance running = SingleInstance.start(instanceFile,
                request -> calls.incrementAndGet()).orElseThrow()) {
            assertFalse(SingleInstance.forwardIfRunning(instanceFile,
                    new String[] {"fhirviewer:///not-a-launch"}));
            assertFalse(SingleInstance.sendToRunning(instanceFile, "fhirviewer:///not-a-launch"));
            assertEquals(0, calls.get());
        }
    }

    @Test
    void doesNotDelayAnInvalidLaunchLinkWhileStarting() throws Exception {
        Path lockFile = tempDir.resolve("instance.lock");
        try (FileChannel channel = FileChannel.open(lockFile,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock held = channel.lock()) {
            long start = System.nanoTime();
            assertFalse(SingleInstance.forwardIfRunning(instanceFile,
                    new String[] {"fhirviewer:///not-a-launch"}, 2_000));
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue(elapsed < 1_000,
                    "an invalid link starts the app at once so the workbench can explain it");
        }
    }

    @Test
    void rejectsAConnectionWithTheWrongToken() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        try (SingleInstance running = SingleInstance.start(instanceFile,
                request -> calls.incrementAndGet()).orElseThrow()) {
            String[] address = instanceAddress();
            assertEquals("NO", exchange(Integer.parseInt(address[0]),
                    "wrong\tLAUNCH\t" + LAUNCH_LINK));
            assertEquals(0, calls.get(), "a wrong token must not forward a request");
        }
    }

    @Test
    void rejectsAnInvalidLaunchLinkEvenWithTheRightToken() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        try (SingleInstance running = SingleInstance.start(instanceFile,
                request -> calls.incrementAndGet()).orElseThrow()) {
            String[] address = instanceAddress();
            assertEquals("NO", exchange(Integer.parseInt(address[0]),
                    address[1] + "\tLAUNCH\thttps://ehr.example/not-a-launch"));
            assertEquals(0, calls.get());
        }
    }

    @Test
    void rejectsARelativeFilePathEvenWithTheRightToken() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        try (SingleInstance running = SingleInstance.start(instanceFile,
                request -> calls.incrementAndGet()).orElseThrow()) {
            String[] address = instanceAddress();
            String encoded = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString("patient.json".getBytes(StandardCharsets.UTF_8));
            assertEquals("NO", exchange(Integer.parseInt(address[0]),
                    address[1] + "\tFILE\t" + encoded));
            assertFalse(SingleInstance.sendToRunning(instanceFile, Request.file("patient.json")));
            assertEquals(0, calls.get());
        }
    }

    @Test
    void returnsFalseWhenNoInstanceIsRunning() {
        assertFalse(SingleInstance.sendToRunning(instanceFile, LAUNCH_LINK));
        assertFalse(SingleInstance.forwardIfRunning(instanceFile, new String[] {LAUNCH_LINK}));
        assertFalse(SingleInstance.forwardIfRunning(instanceFile, new String[0]));
    }

    @Test
    void ignoresAStaleInstanceFile() throws Exception {
        int deadPort;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            deadPort = socket.getLocalPort();
        }
        Files.writeString(instanceFile, deadPort + "\nstale-token\n", StandardCharsets.UTF_8);
        assertFalse(SingleInstance.sendToRunning(instanceFile, LAUNCH_LINK));
    }

    @Test
    void ignoresAnOversizedInstanceFile() throws Exception {
        Files.writeString(instanceFile, "1\n" + "x".repeat(1_000), StandardCharsets.UTF_8);
        assertFalse(SingleInstance.sendToRunning(instanceFile, LAUNCH_LINK));
    }

    @Test
    void closeRemovesTheFileAndStopsListening() throws Exception {
        SingleInstance running = SingleInstance.start(instanceFile, request -> { }).orElseThrow();
        running.close();
        assertFalse(Files.exists(instanceFile));
        assertFalse(SingleInstance.sendToRunning(instanceFile, LAUNCH_LINK));
        running.close();
    }

    private String[] instanceAddress() throws IOException {
        List<String> lines = Files.readAllLines(instanceFile, StandardCharsets.UTF_8);
        return new String[] {lines.get(0), lines.get(1)};
    }

    private static String exchange(int port, String message) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 800);
            socket.setSoTimeout(2_000);
            OutputStream out = socket.getOutputStream();
            out.write((message + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            return new BufferedReader(new InputStreamReader(socket.getInputStream(),
                    StandardCharsets.UTF_8)).readLine();
        }
    }
}
