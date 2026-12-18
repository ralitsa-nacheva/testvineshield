package com.rncoding.testvineshield.core.data.disease_risk.alerts
import java.security.MessageDigest
internal object AndroidRiskAlertSha256:RiskAlertSha256 {
 override fun digest(bytes:ByteArray):ByteArray=MessageDigest.getInstance("SHA-256").digest(bytes)
}
