package com.rncoding.testvineshield.core.domain.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.*
import kotlin.test.*

class RiskAlertEvidenceTest {
    @Test fun invalidUnicodeCannotAliasDuringUtf8StorageOrHashing() {
        assertFails { canonicalFields(listOf("\uD800")) }
    }
    @Test fun retryTimeIsNotIdentity() { assertEquals(evidence().canonicalKey, evidence(calculatedAt = 999_999_999).canonicalKey) }
    @Test fun windowsHaveDistinctEvidenceIdentity() { assertNotEquals(evidence().canonicalKey, evidence(25).canonicalKey) }
    @Test fun changedInputsChangeEvidenceIdentity() { assertNotEquals(evidence().canonicalKey, evidence(digest = "c".repeat(64)).canonicalKey) }
    @Test fun changedResultChangesIdentityEvenForSameInputs() { assertNotEquals(evidence().canonicalKey, evidence(level = DiseaseRiskLevel.MODERATE).canonicalKey) }
    @Test fun eachTenantAndModelScopeComponentMatters() {
        val scope = alertScope()
        for (different in listOf(scope.copy(ownerId = 9), scope.copy(vineyardId = 9), scope.copy(blockId = 9),
            scope.copy(diseaseId = 9), scope.copy(modelType = DiseaseRiskModelType.BOTRYTIS), scope.copy(modelVersion = "V-other"),
            scope.copy(configurationFingerprint = "d".repeat(64)), scope.copy(weatherGeneration = "generation-2"))) {
            assertNotEquals(scope.canonicalKey, different.canonicalKey)
        }
    }
    @Test fun lengthPrefixesPreventDelimiterCollisions() {
        assertNotEquals(canonicalFields(listOf("a:b", "c")), canonicalFields(listOf("a", "b:c")))
        assertNotEquals(canonicalFields(listOf("a", "")), canonicalFields(listOf("", "a")))
        assertEquals("2:Ж1:x", canonicalFields(listOf("Ж", "x")))
    }
    @Test fun factorOrderDoesNotChangeIdentity() {
        val factors = listOf(DiseaseRiskFactor("x", 1.0, "°C", true), DiseaseRiskFactor("y", null, null, null))
        assertEquals(evidence(factors = factors).canonicalKey, evidence(factors = factors.reversed()).canonicalKey)
    }
    @Test fun callerMutatingItsFactorListCannotChangeSnapshot() {
        val factors = mutableListOf(DiseaseRiskFactor("x", 1.0, null, true))
        val captured = evidence(factors = factors)
        val key = captured.canonicalKey
        factors.clear()
        assertEquals(1, captured.result.factors.size)
        assertEquals(key, captured.canonicalKey)
    }
    @Test fun signedZeroHasOneNumericIdentity() { assertEquals(evidence(native = 0.0).canonicalKey, evidence(native = -0.0).canonicalKey) }
    @Test fun missingAndLiteralUnitAreDifferent() {
        assertNotEquals(evidence(factors = listOf(DiseaseRiskFactor("x", 1.0, null, null))).canonicalKey,
            evidence(factors = listOf(DiseaseRiskFactor("x", 1.0, "N", null))).canonicalKey)
    }
    @Test fun invalidWindowIsRejected() {
        for ((start, end) in listOf(0L to 0L, 10L to 1L, -1L to 3_600_000L, 0L to 1L))
            assertFailsWith<IllegalArgumentException> { RiskAlertWindow(start, end) }
    }
    @Test fun evidenceCannotPrecedeItsWindowEnd() { assertFailsWith<IllegalArgumentException> { evidence(calculatedAt = 1) } }
    @Test fun invalidFingerprintAndScopeAreRejected() {
        assertFailsWith<IllegalArgumentException> { evidence(digest = "not-a-hash") }
        assertFailsWith<IllegalArgumentException> { alertScope(owner = 0) }
        assertFailsWith<IllegalArgumentException> { alertScope().copy(configurationFingerprint = "A".repeat(64)) }
    }
    @Test fun nonfiniteResultsAndFactorsAreRejected() {
        assertFailsWith<IllegalArgumentException> { evidence(native = Double.NaN) }
        assertFailsWith<IllegalArgumentException> { evidence(factors = listOf(DiseaseRiskFactor("x", Double.POSITIVE_INFINITY, null, null))) }
    }
    @Test fun mismatchedResultIdsCannotBeCapturedUnderAnotherScope() {
        val original = evidence()
        assertFailsWith<IllegalArgumentException> {
            RiskAlertEvidence.capture(original.scope.copy(vineyardId = 8), original.window,
                original.inputFingerprint, original.result)
        }
    }
}
