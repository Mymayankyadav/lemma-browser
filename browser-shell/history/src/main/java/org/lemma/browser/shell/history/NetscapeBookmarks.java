// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import androidx.annotation.Nullable;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/** Reads bookmark data without rendering HTML or resolving any external resources. */
final class NetscapeBookmarks {
    private static final int MAX_TAG_LENGTH = 1_048_576;
    private static final int MAX_LABEL_LENGTH = 8192;

    private NetscapeBookmarks() {}

    interface Receiver {
        String folder(String parentId, String title);
        void link(String folderId, String address, String title, @Nullable Long savedAt, @Nullable Long openedAt);
    }

    static int read(Reader input, Function<String, String> safeAddress, Receiver receiver) throws IOException {
        return new Parser(input, safeAddress, receiver).read();
    }

    private static final class Parser {
        private final Reader input;
        private final Function<String, String> safeAddress;
        private final Receiver receiver;
        private final Deque<String> folders = new ArrayDeque<>();
        private final Deque<String> ignoredContainers = new ArrayDeque<>();
        private final StringBuilder label = new StringBuilder();
        private String capture = "";
        private String pendingFolder;
        private Map<String, String> linkAttributes = Collections.emptyMap();
        private int imported;

        Parser(Reader input, Function<String, String> safeAddress, Receiver receiver) {
            this.input = input;
            this.safeAddress = safeAddress;
            this.receiver = receiver;
            folders.push(BookmarkFolder.MOBILE_ID);
        }

        int read() throws IOException {
            int next;
            while ((next = input.read()) != -1) {
                if (next == '<') {
                    String tag = readTag(input);
                    if (tag != null) accept(tag);
                } else if (ignoredContainers.isEmpty() && !capture.isEmpty() && label.length() < MAX_LABEL_LENGTH) {
                    label.append((char) next);
                }
            }
            return imported;
        }

        private void accept(String tag) throws IOException {
            boolean closing = tag.charAt(0) == '/';
            int start = closing ? 1 : 0;
            int end = start;
            while (end < tag.length() && Character.isLetterOrDigit(tag.charAt(end))) end++;
            if (end < tag.length() && !Character.isWhitespace(tag.charAt(end)) && tag.charAt(end) != '/') return;
            String name = tag.substring(start, end).toLowerCase(Locale.ROOT);

            if (closing) {
                if (!ignoredContainers.isEmpty()) {
                    if (name.equals(ignoredContainers.getFirst())) ignoredContainers.pop();
                    return;
                }
                if (!capture.isEmpty() && name.equals(capture)) finishLabel();
                if (name.equals("dl")) {
                    pendingFolder = null;
                    if (folders.size() > 1) folders.pop();
                }
                return;
            }

            switch (name) {
                case "script":
                    skipScript(input);
                    return;
                case "style", "iframe", "textarea", "title", "xmp", "noscript", "noembed", "noframes":
                    skipRawText(input, name);
                    return;
                case "template", "object", "svg", "math":
                    if (!tag.endsWith("/")) ignoredContainers.push(name);
                    return;
                default:
                    break;
            }
            if (!ignoredContainers.isEmpty()) return;

            switch (name) {
                case "dl":
                    String parent = folders.getFirst();
                    folders.push(pendingFolder == null || pendingFolder.trim().isEmpty()
                            ? parent : receiver.folder(parent, pendingFolder));
                    pendingFolder = null;
                    break;
                case "h3", "a":
                    if (folders.size() == 1) break;
                    pendingFolder = null;
                    capture = name;
                    label.setLength(0);
                    if (name.equals("a")) linkAttributes = attributes(tag.substring(end));
                    break;
                default:
                    break;
            }
        }

        private void finishLabel() {
            String title = decode(label.toString());
            if (capture.equals("h3")) {
                pendingFolder = title;
            } else {
                String href = linkAttributes.get("href");
                String address = href == null ? null : safeAddress.apply(href.trim());
                if (address != null) {
                    receiver.link(folders.getFirst(), address, title,
                            timestamp(linkAttributes.get("add_date")), timestamp(linkAttributes.get("last_visit")));
                    imported++;
                }
                linkAttributes = Collections.emptyMap();
            }
            capture = "";
        }
    }

    private static String readTag(Reader input) throws IOException {
        int first = input.read();
        if (first == '!') {
            int second = input.read();
            if (second == '-' && input.read() == '-') {
                skipComment(input);
                return null;
            }
            readTagBody(input, second);
            return null;
        }
        if (first != '/' && first != '?' && !Character.isLetter(first)) return null;
        return readTagBody(input, first);
    }

    private static String readTagBody(Reader input, int first) throws IOException {
        StringBuilder tag = new StringBuilder();
        int quote = 0;
        boolean truncated = false;
        for (int c = first; c != -1; c = input.read()) {
            if (c == '>' && quote == 0) {
                if (!truncated) return tag.toString();
                // Retain the name so an oversized script tag still suppresses its body.
                int nameEnd = 0;
                while (nameEnd < tag.length() && !Character.isWhitespace(tag.charAt(nameEnd))) nameEnd++;
                return nameEnd == tag.length() ? null : tag.substring(0, nameEnd);
            }
            if (c == quote) quote = 0;
            else if (quote == 0 && (c == '"' || c == '\'')) quote = c;
            if (tag.length() < MAX_TAG_LENGTH) tag.append((char) c);
            else truncated = true;
        }
        return null;
    }

    private static void skipComment(Reader input) throws IOException {
        int dashes = 0;
        int c;
        while ((c = input.read()) != -1) {
            if (c == '>' && dashes >= 2) return;
            dashes = c == '-' ? Math.min(dashes + 1, 2) : 0;
        }
    }

    private static void skipRawText(Reader input, String name) throws IOException {
        String close = "</" + name;
        int matched = 0;
        int c;
        while ((c = input.read()) != -1) {
            if (Character.toLowerCase(c) == close.charAt(matched)) {
                matched++;
                if (matched < close.length()) continue;
                c = input.read();
                if (c == '>') return;
                if (tagDelimiter(c)) {
                    readTagBody(input, c);
                    return;
                }
            }
            matched = c == '<' ? 1 : 0;
        }
    }

    /** HTML script data has escaped and double-escaped states; an inner </script> is not always an end tag. */
    private static void skipScript(Reader input) throws IOException {
        int state = 0; // 0: script data, 1: escaped, 2: double escaped.
        StringBuilder tail = new StringBuilder();
        int c;
        while ((c = input.read()) != -1) {
            if (tagDelimiter(c)) {
                String before = tail.toString();
                if (before.endsWith("</script")) {
                    if (state == 2) state = 1;
                    else {
                        if (c != '>') readTagBody(input, c);
                        return;
                    }
                } else if (state == 1 && before.endsWith("<script")) {
                    state = 2;
                }
            }
            tail.append((char) Character.toLowerCase(c));
            if (tail.length() > 16) tail.delete(0, tail.length() - 16);
            String recent = tail.toString();
            if (state == 0 && recent.endsWith("<!--")) state = 1;
            else if (state != 0 && recent.endsWith("-->")) state = 0;
        }
    }

    private static boolean tagDelimiter(int c) {
        return c == '>' || c == '/' || c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f';
    }

    private static Map<String, String> attributes(String source) {
        Map<String, String> result = new HashMap<>();
        int pos = 0;
        while (pos < source.length()) {
            pos = afterSpace(source, pos);
            int start = pos;
            while (pos < source.length() && isAttributeNameCharacter(source.charAt(pos))) pos++;
            if (pos == start) {
                pos++;
                continue;
            }
            String name = source.substring(start, pos).toLowerCase(Locale.ROOT);
            pos = afterSpace(source, pos);
            int valueStart = pos;
            int valueEnd = pos;
            if (pos < source.length() && source.charAt(pos) == '=') {
                pos = afterSpace(source, pos + 1);
                if (pos < source.length() && (source.charAt(pos) == '"' || source.charAt(pos) == '\'')) {
                    char quote = source.charAt(pos++);
                    valueStart = pos;
                    while (pos < source.length() && source.charAt(pos) != quote) pos++;
                    valueEnd = pos;
                    if (pos < source.length()) pos++;
                } else {
                    valueStart = pos;
                    while (pos < source.length() && !Character.isWhitespace(source.charAt(pos))) pos++;
                    valueEnd = pos;
                }
            }
            if (name.equals("href") || name.equals("add_date") || name.equals("last_visit")) {
                result.putIfAbsent(name, decode(source.substring(valueStart, valueEnd)));
            }
        }
        return result;
    }

    private static int afterSpace(String source, int pos) {
        while (pos < source.length() && Character.isWhitespace(source.charAt(pos))) pos++;
        return pos;
    }

    private static boolean isAttributeNameCharacter(char value) {
        return !Character.isWhitespace(value) && value != '=' && value != '/';
    }

    @Nullable private static Long timestamp(@Nullable String seconds) {
        if (seconds == null) return null;
        try {
            return Math.multiplyExact(Long.parseLong(seconds.trim()), 1000L);
        } catch (ArithmeticException | NumberFormatException invalidTime) {
            return null;
        }
    }

    private static String decode(String text) {
        StringBuilder decoded = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '&') {
                int end = i + 1;
                while (end < text.length() && end - i < 24 && text.charAt(end) != ';') end++;
                if (end < text.length() && text.charAt(end) == ';') {
                    int entity = entity(text.substring(i + 1, end));
                    if (entity >= 0) {
                        decoded.appendCodePoint(entity);
                        i = end;
                        continue;
                    }
                }
            }
            decoded.append(c);
        }
        return decoded.toString();
    }

    private static int entity(String value) {
        return switch (value) {
            case "amp", "AMP" -> '&';
            case "lt", "LT" -> '<';
            case "gt", "GT" -> '>';
            case "quot", "QUOT" -> '"';
            case "apos" -> '\'';
            case "nbsp" -> 160;
            default -> numericEntity(value);
        };
    }

    private static int numericEntity(String value) {
        if (!value.startsWith("#")) return -1;
        try {
            boolean hex = value.startsWith("#x") || value.startsWith("#X");
            int point = Integer.parseInt(value.substring(hex ? 2 : 1), hex ? 16 : 10);
            return Character.isValidCodePoint(point) && point != 0
                    && !(point >= Character.MIN_SURROGATE && point <= Character.MAX_SURROGATE) ? point : -1;
        } catch (NumberFormatException invalidEntity) {
            return -1;
        }
    }

    static void write(Writer output, List<BookmarkFolder> folders, List<Bookmark> bookmarks) throws IOException {
        Map<String, List<BookmarkFolder>> children = new HashMap<>();
        for (BookmarkFolder folder : folders) {
            children.computeIfAbsent(folder.parentId, parent -> new ArrayList<>()).add(folder);
        }
        Map<String, List<Bookmark>> byFolder = new HashMap<>();
        for (Bookmark bookmark : bookmarks) {
            byFolder.computeIfAbsent(bookmark.folderId, folder -> new ArrayList<>()).add(bookmark);
        }

        output.write("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n"
                + "<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n"
                + "<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n");
        Deque<Iterator<BookmarkFolder>> levels = new ArrayDeque<>();
        levels.push(writeLevel(output, children, byFolder, BookmarkFolder.MOBILE_ID));
        while (!levels.isEmpty()) {
            Iterator<BookmarkFolder> level = levels.getFirst();
            if (level.hasNext()) {
                BookmarkFolder child = level.next();
                output.write("<DT><H3>" + escape(child.title) + "</H3>\n");
                levels.push(writeLevel(output, children, byFolder, child.id));
            } else {
                output.write("</DL><p>\n");
                levels.pop();
            }
        }
    }

    private static Iterator<BookmarkFolder> writeLevel(
        Writer output, Map<String, List<BookmarkFolder>> children,
        Map<String, List<Bookmark>> byFolder, String folderId
    ) throws IOException {
        output.write("<DL><p>\n");
        for (Bookmark bookmark : byFolder.getOrDefault(folderId, Collections.emptyList())) {
            output.write("<DT><A HREF=\"" + escape(bookmark.address) + "\" ADD_DATE=\""
                    + Math.floorDiv(bookmark.savedAt, 1000L) + "\"");
            if (bookmark.lastOpenedAt != null) {
                output.write(" LAST_VISIT=\"" + Math.floorDiv(bookmark.lastOpenedAt, 1000L) + "\"");
            }
            output.write(">" + escape(bookmark.title) + "</A>\n");
        }
        return children.getOrDefault(folderId, Collections.emptyList()).iterator();
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
