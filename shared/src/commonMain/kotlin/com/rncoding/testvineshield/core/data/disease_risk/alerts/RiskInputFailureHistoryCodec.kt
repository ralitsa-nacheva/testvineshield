package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskModelType
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.canonicalFields
import kotlinx.serialization.json.*

internal data class RiskInputFailureHistoryOrigin(val ownerId:Long,val vineyardId:Long,val blockId:Long,val diseaseId:Long,val key:String)
/** Inert origin record. Neither decode nor restore issues execution/session authority. */
internal object RiskInputFailureHistoryCodec {
 const val MAX_BYTES=4*1024*1024
 val nullable=setOf(11,12,14,15)
 val numeric=setOf(1,2,3,4,8,9,11,12,16)
 private val uuid=Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
 fun encode(row:List<String?>):String {
  require(row.size==18)
  var bytes="{\"version\":4,\"kind\":\"INPUT_FAILURE_HISTORY\",\"row\":[".length.toLong()+2+17
  for((i,cell) in row.withIndex()) {
   if(cell==null) {require(i in nullable);bytes+=4} else {
    val max=when(i){13,15->1_048_576;else->128}
    require(cell.length<=max && cell.encodeToByteArray(throwOnInvalidSequence=true).size<=max)
    bytes+=JsonPrimitive(cell).toString().encodeToByteArray(throwOnInvalidSequence=true).size
   }
   require(bytes<=MAX_BYTES)
  }
  val body=buildJsonObject {put("version",4);put("kind","INPUT_FAILURE_HISTORY");put("row",JsonArray(row.map {if(it==null)JsonNull else JsonPrimitive(it)}))}.toString()
  validate(body);return body
 }
 fun cells(body:String):List<String?> {
  require(body.length<=MAX_BYTES && body.encodeToByteArray(throwOnInvalidSequence=true).size<=MAX_BYTES)
  var depth=0;var quoted=false;var escaped=false
  for(c in body)if(quoted) {if(escaped)escaped=false else if(c=='\\')escaped=true else if(c=='"')quoted=false}
   else when(c){'"'->quoted=true;'[','{'->{depth++;require(depth<=8)};']','}'->{depth--;require(depth>=0)}}
  require(!quoted && depth==0)
  val o=Json.parseToJsonElement(body).jsonObject
  require(o.keys.toList()==listOf("version","kind","row") && o["version"]==JsonPrimitive(4) && o["kind"]==JsonPrimitive("INPUT_FAILURE_HISTORY") && o.toString()==body)
  val a=o.getValue("row").jsonArray;require(a.size==18)
  val row=a.mapIndexed {i,e ->if(e==JsonNull){require(i in nullable);null}else {val p=e.jsonPrimitive;require(p.isString);p.content}}
  fun n(i:Int,positive:Boolean=true):Long {val s=requireNotNull(row[i]);val n=s.toLong();require(n.toString()==s && if(positive)n>0 else n>=0);return n}
  require(uuid.matches(requireNotNull(row[0])))
  listOf(1,2,3,4,16).forEach {n(it)};listOf(8,9).forEach {n(it,false)}
  require(n(16)==n(1) && n(9,false)>=n(8,false))
  DiseaseRiskModelType.valueOf(requireNotNull(row[5]));RiskInputFailureKind.valueOf(requireNotNull(row[10]))
  require(row[17] in setOf("PROTECTED","STALE_SOURCE","STALE_CURSOR"))
  for(i in listOf(6,7))require(!row[i].isNullOrBlank() && row[i]!!.encodeToByteArray(throwOnInvalidSequence=true).size<=128)
  require((row[11]==null)==(row[12]==null))
  if(row[11]!=null)require(n(12)>n(11,false) && n(12)<=n(8,false))
  require(row[13]?.startsWith("risk-input-source-v2;")==true)
  require((row[14]==null)==(row[15]==null))
  for((i,cell) in row.withIndex())if(cell!=null)require(cell.encodeToByteArray(throwOnInvalidSequence=true).size<=if(i in setOf(13,15))1_048_576 else 128)
  if(row[14]!=null)require(!row[14].isNullOrBlank())
  return row
 }
 fun validate(body:String):RiskInputFailureHistoryOrigin {
  val r=cells(body)
  return RiskInputFailureHistoryOrigin(r[1]!!.toLong(),r[2]!!.toLong(),r[3]!!.toLong(),r[4]!!.toLong(),canonicalFields(listOf("risk-input-failure-history-v1",r[1]!!,r[0]!!)))
 }
}
