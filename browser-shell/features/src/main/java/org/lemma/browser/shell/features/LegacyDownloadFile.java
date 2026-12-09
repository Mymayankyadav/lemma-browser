// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.attribute.BasicFileAttributes;

/** A filename can be reused by Android Files. An old row never owns its replacement. */
public final class LegacyDownloadFile {
    private LegacyDownloadFile() {}

    public static String identity(File file) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(file.toPath(), BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        return identity(attributes);
    }

    private static String identity(BasicFileAttributes attributes) throws IOException {
        Object key = attributes.fileKey();
        if (!attributes.isRegularFile() || key == null) throw new IOException("File identity unavailable");
        return key + "|" + attributes.lastModifiedTime() + "|" + attributes.size();
    }

    /** /proc/self/fd is supplied only by the provider after opening its own descriptor. */
    public static boolean matchesOpened(File descriptor, String expected) throws IOException {
        return expected != null && expected.equals(identityOpened(descriptor));
    }

    public static String identityOpened(File descriptor) throws IOException {
        return identity(Files.readAttributes(descriptor.toPath(), BasicFileAttributes.class));
    }

    public static boolean matches(File file, String expected) throws IOException {
        if (expected == null) return false;
        try {
            return expected.equals(identity(file));
        } catch (NoSuchFileException missing) {
            return false;
        }
    }

    public static boolean delete(File file, String expected) throws IOException {
        if (!Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return true;
        if (!matches(file, expected)) return false;
        return Files.deleteIfExists(file.toPath());
    }
}
