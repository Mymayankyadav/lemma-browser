// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** A kernel lease keeps live handoffs separate from files abandoned by a dead browser process. */
public final class StagedHandoffFiles implements AutoCloseable {
    private static final String ROOT = "lemma-handoffs";
    private static final Map<String, StagedHandoffFiles> OWNERS = new HashMap<>();
    private static final Map<String, StagedHandoffFiles> LIVE = new HashMap<>();
    private final File directory;
    private final FileChannel channel;
    private final FileLock lease;

    private StagedHandoffFiles(File directory, FileChannel channel, FileLock lease) {
        this.directory = directory;
        this.channel = channel;
        this.lease = lease;
    }

    public String generation() { return directory.getName(); }

    public static synchronized StagedHandoffFiles forProcess(File cache) throws IOException {
        String key = cache.getCanonicalPath();
        StagedHandoffFiles owner = OWNERS.get(key);
        if (owner == null || !owner.lease.isValid()) {
            owner = open(cache);
            OWNERS.put(key, owner);
        } else sweep(cache);
        return owner;
    }

    /** Also usable by a separate process: the lease is held until close or process death. */
    public static synchronized StagedHandoffFiles open(File cache) throws IOException {
        File root = root(cache);
        try (FileChannel guard = channel(new File(root, ".sweep")); FileLock ignored = guard.lock()) {
            sweepLocked(root);
            File directory = new File(root, UUID.randomUUID().toString());
            if (!directory.mkdir()) throw new IOException("Could not create handoff owner");
            FileChannel channel = channel(new File(directory, ".lease"));
            try {
                StagedHandoffFiles owner = new StagedHandoffFiles(directory, channel, channel.lock());
                LIVE.put(directory.getCanonicalPath(), owner);
                return owner;
            } catch (IOException | RuntimeException error) {
                channel.close();
                remove(directory.toPath());
                throw error;
            }
        }
    }

    public static synchronized void sweep(File cache) throws IOException {
        File root = root(cache);
        try (FileChannel guard = channel(new File(root, ".sweep")); FileLock ignored = guard.lock()) {
            sweepLocked(root);
        }
    }

    private static void sweepLocked(File root) throws IOException {
        File[] children = root.listFiles();
        if (children == null) throw new IOException("Could not inspect handoff cache");
        for (File child : children) {
            if (!generationName(child.getName()) || !Files.isDirectory(child.toPath(), LinkOption.NOFOLLOW_LINKS)) continue;
            // On POSIX, closing ANY fd for this inode drops this process's record lock.
            // Never even open a probe channel for a lease held in this process.
            if (LIVE.containsKey(child.getCanonicalPath())) continue;
            try (FileChannel probe = channel(new File(child, ".lease"))) {
                FileLock lock = tryLease(probe);
                if (lock != null) {
                    try (lock) { remove(child.toPath()); }
                }
            }
        }
        // Older versions had no live-process lease. A package update terminates those processes.
        remove(new File(root.getParentFile(), "lemma-uploads").toPath());
        remove(new File(root.getParentFile(), "lemma-camera").toPath());
    }

    public static synchronized File uploadDirectory(File cache, String generation) throws IOException {
        File root = root(cache);
        try (FileChannel guard = channel(new File(root, ".sweep")); FileLock ignored = guard.lock()) {
            File owner = owner(root, generation);
            // Do not recreate a directory after its owning process has died and been swept.
            if (!LIVE.containsKey(owner.getCanonicalPath())) {
                try (FileChannel probe = FileChannel.open(new File(owner, ".lease").toPath(), StandardOpenOption.WRITE)) {
                    FileLock lock = tryLease(probe);
                    if (lock != null) {
                        lock.release();
                        throw new IOException("Handoff owner is gone");
                    }
                }
            }
            File upload = new File(owner, "upload-" + UUID.randomUUID());
            if (!upload.mkdir()) throw new IOException("Could not stage selection");
            return upload;
        }
    }

    public File cameraFile() throws IOException {
        if (!lease.isValid()) throw new IOException("Handoff owner is gone");
        return File.createTempFile("capture-", ".jpg", directory);
    }

    public static File cameraFile(File cache, String generation, String name) throws IOException {
        if (name == null || !name.matches("capture-[0-9]+[.]jpg")) throw new IOException("Invalid capture");
        File file = new File(owner(root(cache), generation), name);
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) throw new IOException("Capture is gone");
        return file;
    }

    public static void removeUpload(File file) throws IOException {
        File upload = file.getParentFile();
        File owner = upload == null ? null : upload.getParentFile();
        File root = owner == null ? null : owner.getParentFile();
        if (root != null && root.getName().equals(ROOT) && generationName(owner.getName()) &&
                upload.getName().startsWith("upload-") && generationName(upload.getName().substring(7))) {
            remove(upload.toPath());
        }
    }

    private static File root(File cache) throws IOException {
        File root = new File(cache, ROOT);
        if (!root.isDirectory() && !root.mkdirs()) throw new IOException("Could not open handoff cache");
        return root;
    }

    private static File owner(File root, String generation) throws IOException {
        if (!generationName(generation)) throw new IOException("Invalid handoff owner");
        File directory = new File(root, generation);
        if (!Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) throw new IOException("Handoff owner is gone");
        return directory;
    }

    private static boolean generationName(String value) {
        return value != null && value.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    }

    private static FileChannel channel(File file) throws IOException {
        return FileChannel.open(file.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
    }

    private static FileLock tryLease(FileChannel channel) throws IOException {
        try { return channel.tryLock(); }
        catch (OverlappingFileLockException liveInThisProcess) { return null; }
    }

    private static void remove(Path path) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            try (var children = Files.newDirectoryStream(path)) {
                for (Path child : children) remove(child);
            }
        }
        Files.deleteIfExists(path);
    }

    @Override public void close() throws IOException {
        synchronized (StagedHandoffFiles.class) {
            LIVE.remove(directory.getCanonicalPath());
            lease.release();
            channel.close();
        }
    }
}
