// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import java.security.cert.X509Certificate
import javax.security.auth.x500.X500Principal

/** Only facts advertised by the failed request. They cannot establish the site's identity. */
internal data class CertificateFacts(
    val subject: String?,
    val issuer: String?,
    val from: Long?,
    val until: Long?,
) {
    enum class Timing { EXPIRED, FUTURE, UNKNOWN }

    fun timing(now: Long): Timing = when {
        until != null && until < now -> Timing.EXPIRED
        from != null && from > now -> Timing.FUTURE
        else -> Timing.UNKNOWN
    }

    companion object {
        fun from(certificate: X509Certificate?): CertificateFacts? {
            certificate ?: return null
            return CertificateFacts(
                runCatching { name(certificate.subjectX500Principal) }.getOrNull(),
                runCatching { name(certificate.issuerX500Principal) }.getOrNull(),
                runCatching { certificate.notBefore.time }.getOrNull(),
                runCatching { certificate.notAfter.time }.getOrNull(),
            )
        }

        internal fun name(principal: X500Principal): String? {
            // Avoid treating an escaped comma in another field as the start of a name.
            val subject = principal.getName(X500Principal.RFC2253)
            val common = if ('\\' in subject) null else subject.split(',', '+')
                .filter { it.startsWith("CN=") }.singleOrNull()?.removePrefix("CN=")
            return (common ?: subject).filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }
                .trim().take(240).takeIf { it.isNotBlank() }
        }
    }
}
