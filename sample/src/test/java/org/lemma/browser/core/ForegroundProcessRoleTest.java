// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class ForegroundProcessRoleTest {
    private static final String APP = "test.fixture";
    private static final String PERSONAL = APP + ":foreground";
    private static final String STRICT = APP + ":lemma_private";
    private static final String LOOKUP = APP + ":lemma_lookup";

    @Test public void verifiedForegroundProcessesHaveDistinctRoles() {
        assertEquals(ForegroundProcessRole.PERSONAL, role(PERSONAL, PERSONAL, true));
        assertEquals(ForegroundProcessRole.STRICT_PRIVATE, role(PERSONAL, STRICT, true));
        assertEquals(ForegroundProcessRole.UNSUPPORTED, role(PERSONAL, LOOKUP, true));
        assertEquals(ForegroundProcessRole.PERSONAL, role(APP, APP, false));
        assertEquals(ForegroundProcessRole.UNSUPPORTED, role(PERSONAL, STRICT, false));
    }

    @Test public void reservedProcessesAreInvalidPersonalDeclarations() {
        for (String declaration : new String[]{STRICT, LOOKUP}) {
            for (String current : new String[]{PERSONAL, STRICT, LOOKUP}) {
                assertEquals(ForegroundProcessRole.UNSUPPORTED, role(declaration, current, true));
            }
        }
    }

    @Test public void unresolvedProcessEvidenceLeavesBothRolesUnavailable() {
        assertEquals(ForegroundProcessRole.UNSUPPORTED, role(null, STRICT, true));
        assertEquals(ForegroundProcessRole.UNSUPPORTED, role(" ", PERSONAL, true));
        assertEquals(ForegroundProcessRole.UNSUPPORTED, role(":lemma_private", ":lemma_private", true));
        assertEquals(ForegroundProcessRole.UNSUPPORTED, role(PERSONAL, null, true));
        assertEquals(ForegroundProcessRole.UNSUPPORTED, role(PERSONAL, APP + ":other", true));
    }

    private static ForegroundProcessRole role(String personal, String current, boolean supported) {
        return ForegroundProcessRole.resolve(APP, personal, current, supported);
    }
}
