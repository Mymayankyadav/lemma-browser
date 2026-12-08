// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

import java.lang.reflect.Proxy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GeckoDelegateForwardingTest {
    @Test fun everyPinnedJavaCallbackReachesTheExistingOwnerWithItsArguments() {
        val wrappers = listOf(
            ForwardingGeckoDelegates.Navigation::class.java,
            ForwardingGeckoDelegates.Progress::class.java,
            ForwardingGeckoDelegates.Prompts::class.java,
            ForwardingGeckoDelegates.Selection::class.java,
            ForwardingGeckoDelegates.Media::class.java,
        )
        for (wrapper in wrappers) {
            val contract = wrapper.interfaces.single()
            var receivedName: String? = null
            var receivedArguments: Array<out Any?>? = null
            val original = Proxy.newProxyInstance(contract.classLoader, arrayOf(contract)) { _, method, args ->
                receivedName = method.name
                receivedArguments = args
                null
            }
            val decorated = wrapper.getConstructor(contract).newInstance(original)
            for (callback in contract.methods.filter { it.isDefault }) {
                receivedName = null
                receivedArguments = null
                // No engine/Android runtime is needed: the decorator must pass references unchanged.
                val arguments = callback.parameterTypes.map { type ->
                    when (type) {
                        Boolean::class.javaPrimitiveType, java.lang.Boolean::class.java -> true
                        Int::class.javaPrimitiveType -> 37
                        Long::class.javaPrimitiveType -> 127L
                        String::class.java -> "https://fixture.example/owner"
                        else -> null
                    }
                }.toTypedArray()
                assertNull(callback.invoke(decorated, *arguments))
                assertEquals("Lost ${contract.simpleName}.${callback.name}", callback.name, receivedName)
                assertArrayEquals("Changed arguments for ${callback.name}", arguments, receivedArguments)
            }
        }
    }
}
