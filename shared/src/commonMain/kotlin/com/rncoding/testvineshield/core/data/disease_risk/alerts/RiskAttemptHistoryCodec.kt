package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskModelType
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.canonicalFields
import kotlinx.serialization.json.*

internal data class RiskAttemptHistoryOrigin(val ownerId:Long,val vineyardId:Long,val blockId:Long,val diseaseId:Long,val key:String)
/** Inert origin record. Neither decode nor restore issues execution/session authority. */
internal object RiskAttemptHistoryCodec {
 const val MAX_BYTES=4*1024*1024
 val nullable=setOf(15,16,19,20)
 val numeric=setOf(1,2,3,4,8,9,10,11,12,17,19,20)
 private val uuid=Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
 fun encode(row:List<String?>):String {
  require(row.size==21)
  var bytes="{\"version\":3,\"kind\":\"ATTEMPT_HISTORY\",\"row\":[".length.toLong()+2+20
  for((i,cell) in row.withIndex()) {
   if(cell==null) {require(i in nullable);bytes+=4} else {
    val max=when(i){13->RiskCapturedInputCodec.MAX_BYTES;14->1_048_576;16->1_048_576;else->128}
    require(cell.length<=max && cell.encodeToByteArray(throwOnInvalidSequence=true).size<=max)
    bytes+=JsonPrimitive(cell).toString().encodeToByteArray(throwOnInvalidSequence=true).size
   }
   require(bytes<=MAX_BYTES)
  }
  val body=buildJsonObject {put("version",3);put("kind","ATTEMPT_HISTORY");put("row",JsonArray(row.map {if(it==null)JsonNull else JsonPrimitive(it)}))}.toString()
  validate(body);return body
 }
 fun cells(body:String):List<String?> {
  require(body.length<=MAX_BYTES && body.encodeToByteArray(throwOnInvalidSequence=true).size<=MAX_BYTES)
  var depth=0;var quoted=false;var escaped=false
  for(c in body)if(quoted) {if(escaped)escaped=false else if(c=='\\')escaped=true else if(c=='"')quoted=false}
   else when(c){'"'->quoted=true;'[','{'->{depth++;require(depth<=8)};']','}'->{depth--;require(depth>=0)}}
  require(!quoted && depth==0)
  val o=Json.parseToJsonElement(body).jsonObject
  require(o.keys.toList()==listOf("version","kind","row") && o["version"]==JsonPrimitive(3) && o["kind"]==JsonPrimitive("ATTEMPT_HISTORY") && o.toString()==body)
  val a=o.getValue("row").jsonArray;require(a.size==21)
  val row=a.mapIndexed {i,e ->if(e==JsonNull){require(i in nullable);null}else {val p=e.jsonPrimitive;require(p.isString);p.content}}
  fun n(i:Int,positive:Boolean=true):Long {val s=requireNotNull(row[i]);val n=s.toLong();require(n.toString()==s && if(positive)n>0 else n>=0);return n}
  require(uuid.matches(requireNotNull(row[0])))
  listOf(1,2,3,4,8).forEach {n(it)};listOf(9,10,11).forEach {n(it,false)}
  require(n(12)>n(11,false) && n(12)<=n(10,false) && n(10,false)<=n(9,false))
  DiseaseRiskModelType.valueOf(requireNotNull(row[5]))
  for(i in listOf(6,7))require(!row[i].isNullOrBlank() && row[i]!!.encodeToByteArray(throwOnInvalidSequence=true).size<=128)
  val input=RiskCapturedInputCodec.decode(requireNotNull(row[13]))
  require(input.vineyardId==n(2) && input.blockId==n(3) && input.diseaseId==n(4))
  require(input.hourlyWeather.firstOrNull()?.timestamp==n(11,false))
  val last=requireNotNull(input.hourlyWeather.lastOrNull()).timestamp
  require(last<=Long.MAX_VALUE-3_600_000L && last+3_600_000L==n(12))
  require(row[14]?.startsWith("risk-input-source-v2;")==true && row[14]!!.encodeToByteArray(throwOnInvalidSequence=true).size<=1_048_576)
  require((row[15]==null)==(row[16]==null))
  if(row[15]!=null)require(row[15]!!.encodeToByteArray(throwOnInvalidSequence=true).size in 1..128)
  if(row[16]!=null)require(row[16]!!.encodeToByteArray(throwOnInvalidSequence=true).size<=1_048_576)
  if(row[18]=="CAPTURED")require(n(17)==1L && row[19]==null && row[20]==null)
  else {require(row[18] in setOf("COMMITTED","INVALIDATED","INTERRUPTED") && n(17)==2L && n(19,false)>=n(9,false));if(row[20]!=null){n(20);require(row[18]=="COMMITTED")}}
  return row
 }
 fun validate(body:String):RiskAttemptHistoryOrigin {
  val r=cells(body)
  return RiskAttemptHistoryOrigin(r[1]!!.toLong(),r[2]!!.toLong(),r[3]!!.toLong(),r[4]!!.toLong(),canonicalFields(listOf("risk-attempt-history-v1",r[1]!!,r[0]!!,r[17]!!)))
 }
}
