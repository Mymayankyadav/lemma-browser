// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core;

/** Resolves one foreground role from the installed declaration and the observed current process. */
enum ForegroundProcessRole {
    PERSONAL,
    STRICT_PRIVATE,
    UNSUPPORTED;

    static final String PRIVATE_SUFFIX = ":lemma_private";
    static final String LOOKUP_SUFFIX = ":lemma_lookup";

    static ForegroundProcessRole resolve(
            String packageName, String personal, String current, boolean strictSupported) {
        if (invalidName(packageName) || invalidName(personal) || invalidName(current)) {
            return UNSUPPORTED;
        }
        String strict = packageName + PRIVATE_SUFFIX;
        String lookup = packageName + LOOKUP_SUFFIX;
        if (personal.equals(strict) || personal.equals(lookup)) {
            return UNSUPPORTED;
        }
        if (current.equals(personal)) {
            return PERSONAL;
        }
        return strictSupported && current.equals(strict) ? STRICT_PRIVATE : UNSUPPORTED;
    }

    private static boolean invalidName(String name) {
        return name == null || name.isEmpty() || !name.equals(name.trim()) || name.startsWith(":");
    }
}
