package com.rncoding.testvineshield.core.domain.security

/** Process-local, issuer-bound session evidence. Never persist or treat as alert consent.
 * Issued only by SessionManager. Revalidation is required immediately around a short operation.
 */
class SessionOperationPermit internal constructor(
    internal val issuer: Any,
    internal val generation: Any,
    val userId: Long,
    internal val createdAt: Long,
    internal val expiresAt: Long
)
