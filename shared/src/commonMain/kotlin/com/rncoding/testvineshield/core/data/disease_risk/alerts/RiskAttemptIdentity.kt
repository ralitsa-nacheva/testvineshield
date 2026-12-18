package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskModelType
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertScope
import kotlinx.serialization.json.*

/** Required OS digest adapter; no weak hash or permissive fallback. This is content identity, not authentication. */
internal fun interface RiskAlertSha256 { fun digest(bytes:ByteArray):ByteArray }
internal data class RiskAttemptIdentity(val scope:RiskAlertScope,val fingerprint:String,val body:String)
internal class RiskAttemptIdentityFactory(private val sha256:RiskAlertSha256) {
 fun hash(bytes:ByteArray):String {
  val output=sha256.digest(bytes);check(output.size==32)
  return output.joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }
 }
 /** UUID, capture/calculation timestamps and terminal metadata do not participate in retry identity.
  * Exact selected input, typed provenance, consent revision and previous state do participate. */
 fun create(row:List<String?>,generation:String):RiskAttemptIdentity {
  RiskAttemptHistoryCodec.encode(row)
  require(generation.isNotBlank() && generation.encodeToByteArray(throwOnInvalidSequence=true).size<=128)
  val body=canonical(listOf("risk-attempt-input-v1")+(1..8).map {row[it]}+(11..16).map {row[it]})
  val input=RiskCapturedInputCodec.decode(requireNotNull(row[13]))
  val config=canonical(listOf("risk-attempt-configuration-v1",row[1],row[2],row[3],row[4],row[5],row[6],row[7],row[8],requireNotNull(input.monitoringStartDate).toString(),"enabled"))
  val scope=RiskAlertScope(row[1]!!.toLong(),row[2]!!.toLong(),row[3]!!.toLong(),row[4]!!.toLong(),
   DiseaseRiskModelType.valueOf(row[5]!!),row[6]!!,hash(config.encodeToByteArray(throwOnInvalidSequence=true)),generation)
  return RiskAttemptIdentity(scope,hash(body.encodeToByteArray(throwOnInvalidSequence=true)),body)
 }
 private fun canonical(fields:List<String?>):String {
  // Escaped JSON can exceed the raw-cell sum: preflight before allocating the serialized body.
  var size=2L
  for((i,field) in fields.withIndex()) {
   if(i>0)size++
   size+=if(field==null)4 else 2L+field.encodeToByteArray(throwOnInvalidSequence=true).size+field.sumOf {ch ->when {ch=='"' || ch=='\\' || ch in listOf('\b','\t','\n','\r','\u000c') ->1L;ch.code<32 ->5L;else ->0L}}
   require(size<=1_048_576) {"Attempt journal identity exceeds its1MiB receipt budget."}
  }
  return JsonArray(fields.map {it?.let(::JsonPrimitive)?:JsonNull}).toString().also {
   require(it.encodeToByteArray(throwOnInvalidSequence=true).size<=1_048_576)
  }
 }
}
