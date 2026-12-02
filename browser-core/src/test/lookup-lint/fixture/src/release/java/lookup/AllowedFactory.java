// SPDX-License-Identifier: MPL-2.0
package fixture.lookup;

import org.lemma.browser.core.LookupSessions;

final class AllowedFactory {
    static LookupSessions accept(LookupSessions factory) {
        return factory;
    }
}
