package com.rncoding.testvineshield.core.data.disease_risk.alerts
import kotlin.test.Test
import kotlin.test.assertEquals
class IosRiskAlertSha256Test {
 private val identity=RiskAttemptIdentityFactory(IosRiskAlertSha256)
 @Test fun emptyDigest() {assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",identity.hash(byteArrayOf()))}
 @Test fun abcDigest() {assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",identity.hash("abc".encodeToByteArray()))}
 @Test fun millionByteDigest() {assertEquals("cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0",identity.hash("a".repeat(1_000_000).encodeToByteArray()))}
}
