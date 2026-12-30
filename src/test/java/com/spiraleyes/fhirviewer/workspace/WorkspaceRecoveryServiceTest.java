package com.spiraleyes.fhirviewer.workspace;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests the close decision contract: a dirty workspace can actually say no.
 *
 * <p>Every path of the old {@code handleCloseDecision()} returned {@code true}, so no
 * prompt could keep the window open. These tests pin the answer to the user's choice.</p>
 */
class WorkspaceRecoveryServiceTest {

    @TempDir
    Path dir;

    private WorkspaceRecoveryService recovery(WorkspaceService workspace,
            WorkspaceRecoveryService.CloseDecision answer, AtomicBoolean asked) {
        return new WorkspaceRecoveryService(workspace, dir, () -> {
            asked.set(true);
            return answer;
        });
    }

    @Test
    @DisplayName("Recovery files are readable by the owner only")
    void recoveryFilesAreOwnerOnly() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                Files.getFileStore(dir).supportsFileAttributeView("posix"),
                "POSIX permissions are not available on this file system");
        WorkspaceService workspace = new WorkspaceService();
        workspace.newWorkspace("Private");
        WorkspaceRecoveryService recovery = recovery(workspace,
                WorkspaceRecoveryService.CloseDecision.PROCEED, new AtomicBoolean());
        recovery.takeSnapshotNow();
        recovery.close();

        Path recoveryDir = dir.resolve(".fhirviewer-recovery");
        assertEquals("rwx------",
                java.nio.file.attribute.PosixFilePermissions.toString(
                        Files.getPosixFilePermissions(recoveryDir)),
                "the recovery directory must not be listed by other local users");
        List<Path> snapshots = snapshotFiles();
        assertEquals(1, snapshots.size());
        assertEquals("rw-------",
                java.nio.file.attribute.PosixFilePermissions.toString(
                        Files.getPosixFilePermissions(recoveryDir.resolve(snapshots.get(0)))),
                "a recovery snapshot must not be readable by other local users");
    }

    @Test
    @DisplayName("A clean workspace closes without asking")
    void cleanWorkspaceDoesNotAsk() {
        AtomicBoolean asked = new AtomicBoolean();
        WorkspaceRecoveryService recovery = recovery(new WorkspaceService(),
                WorkspaceRecoveryService.CloseDecision.CANCEL, asked);

        assertTrue(recovery.handleCloseDecision(), "a clean workspace may close");
        assertFalse(asked.get(), "there is nothing to ask about");
    }

    @Test
    @DisplayName("A dirty workspace stays open when the user cancels")
    void cancelledDecisionKeepsTheWorkspace() {
        WorkspaceService workspace = new WorkspaceService();
        workspace.newWorkspace("Unsaved");
        AtomicBoolean asked = new AtomicBoolean();
        WorkspaceRecoveryService recovery = recovery(workspace,
                WorkspaceRecoveryService.CloseDecision.CANCEL, asked);

        assertFalse(recovery.handleCloseDecision(), "Cancel must stop the close");
        assertTrue(asked.get(), "a dirty workspace must be asked about");
    }

    @Test
    @DisplayName("A dirty workspace closes when the user discards or saves")
    void proceededDecisionCloses() {
        WorkspaceService workspace = new WorkspaceService();
        workspace.newWorkspace("Unsaved");
        AtomicBoolean asked = new AtomicBoolean();
        WorkspaceRecoveryService recovery = recovery(workspace,
                WorkspaceRecoveryService.CloseDecision.PROCEED, asked);

        assertTrue(recovery.handleCloseDecision(), "Proceed must allow the close");
        assertTrue(asked.get());
    }

    @Test
    @DisplayName("Saving leaves no snapshot to offer back")
    void savingLeavesNoSnapshotToRestore() throws Exception {
        WorkspaceService workspace = new WorkspaceService();
        workspace.newWorkspace("Saved");
        Path archive = dir.resolve("saved.fhirworkspace");
        workspace.saveAs(archive);
        workspace.markDirty();
        WorkspaceRecoveryService recovery = recovery(workspace,
                WorkspaceRecoveryService.CloseDecision.PROCEED, new AtomicBoolean());

        recovery.saveCurrentArchive();
        recovery.close();

        assertTrue(Files.isRegularFile(archive), "the save must reach disk");
        assertFalse(workspace.isDirty(), "a saved workspace has nothing to lose");
        assertFalse(recovery.hasRecoverySnapshot(),
                "the state the save replaced must not come back as a recovery point");
        assertEquals(List.of(), snapshotFiles());
    }

    @Test
    @DisplayName("A queued snapshot is discarded when the baseline is reset")
    void aQueuedSnapshotIsDiscardedByAForget() throws Exception {
        WorkspaceService workspace = new WorkspaceService();
        workspace.newWorkspace("Changed");
        WorkspaceRecoveryService recovery = recovery(workspace,
                WorkspaceRecoveryService.CloseDecision.PROCEED, new AtomicBoolean());

        recovery.takeSnapshotNow();
        recovery.forgetSnapshot();
        // close() waits for the thread, so the outcome is settled before asserting.
        recovery.close();

        assertFalse(recovery.hasRecoverySnapshot(),
                "clearing the path must also disown the snapshot still in flight");
        assertEquals(List.of(), snapshotFiles());
    }

    @Test
    @DisplayName("A snapshot that finished before a save is deleted by it")
    void aSnapshotQueuedBeforeASaveIsNotOfferedAfterwards() throws Exception {
        WorkspaceService workspace = new WorkspaceService();
        workspace.newWorkspace("Edited");
        workspace.saveAs(dir.resolve("edited.fhirworkspace"));
        workspace.markDirty();
        WorkspaceRecoveryService recovery = recovery(workspace,
                WorkspaceRecoveryService.CloseDecision.PROCEED, new AtomicBoolean());

        recovery.takeSnapshotNow();
        // Wait for the file instead of racing it: the assertion is about a snapshot that
        // already exists when the save forgets it, not about which thread ran first.
        awaitCompletedSnapshot(recovery);
        recovery.saveCurrentArchive();

        assertEquals(List.of(), snapshotFiles(), "the save must delete the snapshot it replaced");
        recovery.close();

        assertFalse(recovery.hasRecoverySnapshot());
        assertEquals(List.of(), snapshotFiles());
    }

    @Test
    @DisplayName("Closing stops the snapshot thread and keeps what it finished")
    void closeKeepsTheCompletedSnapshot() throws Exception {
        WorkspaceService workspace = new WorkspaceService();
        workspace.newWorkspace("Live");
        WorkspaceRecoveryService recovery = recovery(workspace,
                WorkspaceRecoveryService.CloseDecision.PROCEED, new AtomicBoolean());

        recovery.takeSnapshotNow();
        recovery.close();
        recovery.close();
        recovery.takeSnapshotNow();

        assertTrue(recovery.hasRecoverySnapshot(), "a snapshot taken before closing survives");
        assertEquals(1, snapshotFiles().size());
        assertTrue(recovery.restoreFromLastSnapshot(), "and can still be restored");
        assertTrue(workspace.isDirty(), "a restored workspace has changes to save");
    }

    @Test
    @DisplayName("A snapshot from an earlier session is found and restores workspace metadata")
    void snapshotIsFoundAfterRestartAndRestoresMetadata() throws Exception {
        WorkspaceService firstRun = new WorkspaceService();
        firstRun.newWorkspace("Crashed Session");
        WorkspaceRecoveryService first = recovery(firstRun,
                WorkspaceRecoveryService.CloseDecision.PROCEED, new AtomicBoolean());
        first.takeSnapshotNow();
        first.close();

        WorkspaceService secondRun = new WorkspaceService();
        WorkspaceRecoveryService second = recovery(secondRun,
                WorkspaceRecoveryService.CloseDecision.PROCEED, new AtomicBoolean());
        assertTrue(second.hasRecoverySnapshot(),
                "a new service must discover the snapshot left on disk");
        assertTrue(second.restoreFromLastSnapshot());
        assertEquals("Crashed Session", secondRun.getCurrent().name(),
                "restoring a snapshot must set the workspace metadata");
        assertTrue(secondRun.isDirty());
        assertFalse(second.hasRecoverySnapshot(),
                "a restored snapshot must not be offered again");
        assertEquals(List.of(), snapshotFiles(), "a restored snapshot must be deleted");
        second.close();
    }

    @Test
    @DisplayName("Snapshots are ordered by timestamp, not by workspace id")
    void newestSnapshotUsesTimestamp() throws Exception {
        Path recoveryDir = dir.resolve(".fhirviewer-recovery");
        Files.createDirectories(recoveryDir);
        UUID olderId = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff");
        UUID newerId = UUID.fromString("00000000-0000-0000-0000-000000000001");
        WorkspaceArchiveWriter.write(
                recoveryDir.resolve("workspace-" + olderId + "-2026-01-01T00-00-00Z.snap"),
                new WorkspaceMetadata(WorkspaceMetadata.CURRENT_SCHEMA_VERSION, olderId, "Older"));
        WorkspaceArchiveWriter.write(
                recoveryDir.resolve("workspace-" + newerId + "-2026-02-01T00-00-00Z.snap"),
                new WorkspaceMetadata(WorkspaceMetadata.CURRENT_SCHEMA_VERSION, newerId, "Newer"));

        WorkspaceService workspace = new WorkspaceService();
        WorkspaceRecoveryService recovery = recovery(workspace,
                WorkspaceRecoveryService.CloseDecision.PROCEED, new AtomicBoolean());

        assertTrue(recovery.hasRecoverySnapshot(), "both snapshots should be found");
        assertTrue(recovery.restoreFromLastSnapshot(), "the newest snapshot should restore");
        assertEquals("Newer", workspace.getCurrent().name(),
                "the later timestamp must win even when an earlier one has a larger id");
        recovery.close();
    }

    @Test
    @DisplayName("Restoring the newest snapshot removes older snapshots of the same workspace")
    void restoreConsumesOlderSnapshotsOfSameWorkspace() throws Exception {
        Path recoveryDir = dir.resolve(".fhirviewer-recovery");
        Files.createDirectories(recoveryDir);
        UUID id = UUID.randomUUID();
        for (String stamp : List.of("2026-01-01T00-00-00Z", "2026-01-02T00-00-00Z")) {
            WorkspaceArchiveWriter.write(
                    recoveryDir.resolve("workspace-" + id + "-" + stamp + ".snap"),
                    new WorkspaceMetadata(WorkspaceMetadata.CURRENT_SCHEMA_VERSION, id,
                            "State " + stamp));
        }

        WorkspaceRecoveryService recovery = recovery(new WorkspaceService(),
                WorkspaceRecoveryService.CloseDecision.PROCEED, new AtomicBoolean());
        assertTrue(recovery.restoreFromLastSnapshot());
        assertFalse(recovery.hasRecoverySnapshot());
        assertEquals(List.of(), snapshotFiles(),
                "older copies of the restored workspace must not be offered again");
        recovery.close();
    }

    @Test
    @DisplayName("Forgetting a snapshot removes only snapshots this service wrote")
    void forgetSnapshotDeletesOnlyOwnedSnapshots() throws Exception {
        WorkspaceService workspace = new WorkspaceService();
        workspace.newWorkspace("Owned");
        WorkspaceRecoveryService recovery = recovery(workspace,
                WorkspaceRecoveryService.CloseDecision.PROCEED, new AtomicBoolean());
        recovery.takeSnapshotNow();
        awaitCompletedSnapshot(recovery);

        Path recoveryDir = dir.resolve(".fhirviewer-recovery");
        UUID otherId = UUID.randomUUID();
        Path other = recoveryDir.resolve(
                "workspace-" + otherId + "-2026-01-01T00-00-00Z.snap");
        WorkspaceArchiveWriter.write(other,
                new WorkspaceMetadata(WorkspaceMetadata.CURRENT_SCHEMA_VERSION, otherId, "Other"));
        Files.writeString(recoveryDir.resolve("unrelated.txt"), "keep");

        recovery.forgetSnapshot();
        recovery.close();

        assertFalse(recovery.hasRecoverySnapshot());
        assertTrue(Files.isRegularFile(other), "another service's snapshot must survive");
        assertTrue(Files.isRegularFile(recoveryDir.resolve("unrelated.txt")));
        assertEquals(2, snapshotFiles().size());
    }

    @Test
    @DisplayName("Saving in one window keeps another window's snapshot")
    void saveInOneWindowKeepsAnotherWindowsSnapshot() throws Exception {
        WorkspaceService first = new WorkspaceService();
        first.newWorkspace("First");
        first.saveAs(dir.resolve("first.fhirworkspace"));
        first.markDirty();
        WorkspaceService second = new WorkspaceService();
        second.newWorkspace("Second");
        second.saveAs(dir.resolve("second.fhirworkspace"));
        second.markDirty();

        WorkspaceRecoveryService firstRecovery = recovery(first,
                WorkspaceRecoveryService.CloseDecision.PROCEED, new AtomicBoolean());
        WorkspaceRecoveryService secondRecovery = recovery(second,
                WorkspaceRecoveryService.CloseDecision.PROCEED, new AtomicBoolean());
        try {
            firstRecovery.takeSnapshotNow();
            secondRecovery.takeSnapshotNow();
            awaitCompletedSnapshot(firstRecovery);
            awaitCompletedSnapshot(secondRecovery);
            assertEquals(2, snapshotFiles().size());

            firstRecovery.saveCurrentArchive();

            assertFalse(firstRecovery.hasRecoverySnapshot());
            assertTrue(secondRecovery.hasRecoverySnapshot(),
                    "saving in one window must not remove another window's snapshot");
            assertEquals(1, snapshotFiles().size());
            assertTrue(secondRecovery.restoreFromLastSnapshot());
            assertEquals("Second", second.getCurrent().name());
            assertEquals(List.of(), snapshotFiles());
        } finally {
            firstRecovery.close();
            secondRecovery.close();
        }
    }

    @Test
    @DisplayName("A snapshot queued during a reset survives after the in-flight snapshot is discarded")
    void snapshotQueuedDuringForgetSurvives() throws Exception {
        CountDownLatch captureStarted = new CountDownLatch(1);
        CountDownLatch releaseCapture = new CountDownLatch(1);
        WorkspaceStateProvider blocking = new WorkspaceStateProvider() {
            @Override
            public String providerId() {
                return "connections";
            }

            @Override
            public Object capture() {
                captureStarted.countDown();
                try {
                    releaseCapture.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return Map.of();
            }

            @Override
            public void restore(Object snapshot) {
            }
        };
        WorkspaceService workspace = new WorkspaceService(List.of(blocking));
        workspace.newWorkspace("Race");
        WorkspaceRecoveryService recovery = recovery(workspace,
                WorkspaceRecoveryService.CloseDecision.PROCEED, new AtomicBoolean());
        try {
            recovery.takeSnapshotNow();
            assertTrue(captureStarted.await(5, TimeUnit.SECONDS),
                    "the first snapshot should reach the blocking capture");
            recovery.forgetSnapshot();
            recovery.takeSnapshotNow();
            releaseCapture.countDown();
            recovery.close();

            assertTrue(recovery.hasRecoverySnapshot(),
                    "the snapshot queued after forget must survive");
            assertEquals(1, snapshotFiles().size());
        } finally {
            releaseCapture.countDown();
            recovery.close();
        }
    }

    /** Waits until the queued snapshot has been written and registered. */
    private void awaitCompletedSnapshot(WorkspaceRecoveryService recovery) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!recovery.hasRecoverySnapshot() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(recovery.hasRecoverySnapshot(), "the snapshot should reach disk before the save");
    }

    /** The {@code .snap} files in the recovery directory this test's service writes to. */
    private List<Path> snapshotFiles() throws Exception {
        try (Stream<Path> entries = Files.list(dir.resolve(".fhirviewer-recovery"))) {
            return entries.map(Path::getFileName).sorted().toList();
        }
    }
}
