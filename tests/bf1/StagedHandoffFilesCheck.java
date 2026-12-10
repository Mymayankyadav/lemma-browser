// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

public final class StagedHandoffFilesCheck {
    public static void main(String[] args) throws Exception {
        File cache = new File(args[0]);
        if (args.length > 1 && args[1].equals("sweep")) {
            StagedHandoffFiles.sweep(cache);
            return;
        }
        if (args.length > 1 && args[1].equals("owner")) {
            StagedHandoffFiles owner = StagedHandoffFiles.open(cache);
            Files.writeString(owner.cameraFile().toPath(), "synthetic camera");
            File upload = StagedHandoffFiles.uploadDirectory(cache, owner.generation());
            Files.writeString(new File(upload, "selected.txt").toPath(), "synthetic selection");
            System.out.println(owner.generation());
            System.out.flush();
            // The parent kills this process, exercising kernel release without a Java close callback.
            System.in.read();
            return;
        }
        Path legacyUpload = cache.toPath().resolve("lemma-uploads/old/file.txt");
        Path legacyCamera = cache.toPath().resolve("lemma-camera/capture-1.jpg");
        Files.createDirectories(legacyUpload.getParent());
        Files.createDirectories(legacyCamera.getParent());
        Files.writeString(legacyUpload, "abandoned upload");
        Files.writeString(legacyCamera, "abandoned camera");
        try (StagedHandoffFiles personal = StagedHandoffFiles.open(cache)) {
            check(!Files.exists(legacyUpload) && !Files.exists(legacyCamera), "legacy orphans survived");
            File photo = personal.cameraFile();
            File upload = StagedHandoffFiles.uploadDirectory(cache, personal.generation());
            File selection = new File(upload, "chosen.txt");
            Files.writeString(selection.toPath(), "live selection");
            Files.writeString(photo.toPath(), "live photo");
            StagedHandoffFiles.sweep(cache);
            // Opening/closing a local probe fd used to release this process's POSIX record lock.
            Process sweep = child(cache, "sweep");
            check(sweep.waitFor(10, TimeUnit.SECONDS) && sweep.exitValue() == 0, "foreign sweep failed");
            check(photo.isFile() && selection.isFile(), "a foreign sweep deleted this process's live files");
            check(StagedHandoffFiles.cameraFile(cache, personal.generation(), photo.getName()).equals(photo), "camera URI lost its file");
            StagedHandoffFiles.removeUpload(selection);
            check(!upload.exists() && photo.exists(), "per-tab cleanup removed another handoff");

            Process owner = child(cache, "owner");
            String generation;
            try {
                generation = owner.inputReader().readLine();
                check(generation != null, "child did not publish its generation");
                File other = new File(cache, "lemma-handoffs/" + generation);
                StagedHandoffFiles.sweep(cache);
                check(other.isDirectory() && other.list().length == 3, "live foreign handoffs were deleted");
                owner.destroyForcibly();
                check(owner.waitFor(10, TimeUnit.SECONDS), "child did not exit");
                StagedHandoffFiles.sweep(cache);
                check(!other.exists(), "crashed process retained upload/photo files");
                check(photo.isFile(), "crash cleanup deleted another process's photo");
                try {
                    StagedHandoffFiles.uploadDirectory(cache, generation);
                    throw new AssertionError("dead owner was resurrected");
                } catch (java.io.IOException expected) { }
            } finally { owner.destroyForcibly(); }
            try {
                StagedHandoffFiles.cameraFile(cache, "../outside", photo.getName());
                throw new AssertionError("invalid generation was accepted");
            } catch (java.io.IOException expected) { }
        }
        StagedHandoffFiles.sweep(cache);
        check(new File(cache, "lemma-handoffs").list().length == 1, "closed generation survived");
        System.out.println("PASS: live-process isolation, process-death upload/photo cleanup, local-fd lease retention, legacy cleanup, URI validation, dead-owner refusal");
    }

    private static Process child(File cache, String operation) throws Exception {
        return new ProcessBuilder(new File(System.getProperty("java.home"), "bin/java").toString(),
                "-cp", System.getProperty("java.class.path"), StagedHandoffFilesCheck.class.getName(),
                cache.getAbsolutePath(), operation).redirectError(ProcessBuilder.Redirect.INHERIT).start();
    }

    private static void check(boolean success, String message) {
        if (!success) throw new AssertionError(message);
    }
}
