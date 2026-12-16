package com.rncoding.testvineshield.core.domain.security

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Carries original in-process authority across weather refresh; never persisted or serialized. */
class RiskEvaluationSessionContext(
    val permit: SessionOperationPermit,
    val vineyardId: Long
) : AbstractCoroutineContextElement(Key) {
    init { require(vineyardId > 0) }
    companion object Key : CoroutineContext.Key<RiskEvaluationSessionContext>
}
