package com.rncoding.testvineshield.core.data.disease_risk.alerts
import kotlinx.cinterop.*
import platform.CommonCrypto.CC_SHA256
@OptIn(ExperimentalForeignApi::class)
internal object IosRiskAlertSha256:RiskAlertSha256 {
 override fun digest(bytes:ByteArray):ByteArray {
  val result=ByteArray(32)
  bytes.usePinned {input ->result.usePinned {output ->
   check(CC_SHA256(if(bytes.isEmpty())null else input.addressOf(0),bytes.size.toUInt(),output.addressOf(0).reinterpret())!=null)
  }}
  return result
 }
}
