// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

/** Include the B47 conversation composer/panel fixture in the selected device runner, not only B34. */
class B47ConversationComposerFixtureTest : GuardedBrowserFixtureTest() {
    fun testConversationComposerAndPanels() {
        B47ConversationFixture.exercise(instrumentation)
    }
}
