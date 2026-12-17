package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskModelType
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertConsentAction
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.canonicalFields
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

internal data class RiskConsentHistoryOrigin(
    val ownerId:Long,val vineyardId:Long,val blockId:Long,val diseaseId:Long,
    val modelType:DiseaseRiskModelType,val revision:Long,val key:String
)

/** Inert origin evidence only. No local ID remapping, SQL or conversion into a live grant. */
internal object RiskConsentHistoryCodec {
    const val MAX_BYTES=4*1024*1024
    const val MAX_DECISIONS=100_000
    fun encode(consent:List<String?>,audit:List<List<String?>>):String {
        require(audit.isNotEmpty() && audit.size<=MAX_DECISIONS)
        var bytes="{\"version\":2,\"kind\":\"CONSENT_HISTORY\",\"consent\":".length.toLong()+",\"audit\":[]}".length
        fun measure(value:List<String?>) {
            require(value.size==13);bytes+=14 // Brackets plus twelve commas.
            for(cell in value) {
                if(cell==null) bytes+=4 else {
                    require(cell.length<=128 && cell.encodeToByteArray(throwOnInvalidSequence=true).size<=128)
                    bytes+=JsonPrimitive(cell).toString().encodeToByteArray(throwOnInvalidSequence=true).size
                }
                require(bytes<=MAX_BYTES)
            }
        }
        measure(consent);audit.forEach(::measure);bytes+=audit.size-1
        require(bytes<=MAX_BYTES)
        fun row(value:List<String?>)=JsonArray(value.map {if(it==null) JsonNull else JsonPrimitive(it)})
        val body=buildJsonObject {
            put("version",2);put("kind","CONSENT_HISTORY");put("consent",row(consent));put("audit",JsonArray(audit.map(::row)))
        }.toString()
        validate(body);return body
    }
    fun validate(body:String):RiskConsentHistoryOrigin {
        require(body.length<=MAX_BYTES && body.encodeToByteArray(throwOnInvalidSequence=true).size<=MAX_BYTES)
        var depth=0;var quoted=false;var escaped=false
        for(c in body) {
            if(quoted) {if(escaped) escaped=false else if(c=='\\') escaped=true else if(c=='"') quoted=false}
            else when(c) {'"' -> quoted=true;'{','[' -> {depth++;require(depth<=8)};'}',']' -> {depth--;require(depth>=0)}}
        }
        require(!quoted && depth==0)
        val root=Json.parseToJsonElement(body).jsonObject
        require(root.keys.toList()==listOf("version","kind","consent","audit") && root.getValue("version").toString()=="2")
        require(root.getValue("kind")==JsonPrimitive("CONSENT_HISTORY") && root.toString()==body)
        fun number(value:String?,positive:Boolean=true):Long {
            val n=requireNotNull(value).toLong();require(n.toString()==value && if(positive) n>0 else n>=0);return n
        }
        fun row(element:JsonElement):List<String?> {
            val cells=element.jsonArray;require(cells.size==13)
            val values=cells.mapIndexed {i,v -> if(v==JsonNull) {require(i==10);null} else {
                val p=v.jsonPrimitive;require(p.isString);p.content.also {require(it.encodeToByteArray(throwOnInvalidSequence=true).size<=128)}
            }}
            (0..3).forEach {number(values[it])};DiseaseRiskModelType.valueOf(requireNotNull(values[4]));number(values[5])
            require(values[6] in setOf("0","1"))
            val date=requireNotNull(values[7]);require(LocalDate.parse(date).toString()==date)
            require(!values[8].isNullOrBlank() && !values[9].isNullOrBlank())
            number(values[11],false)
            val action=RiskAlertConsentAction.valueOf(requireNotNull(values[12]))
            if(action==RiskAlertConsentAction.USER_DECISION) number(values[10])
            else require(values[10]==null && values[6]=="0")
            return values
        }
        val consent=row(root.getValue("consent"));val decisions=root.getValue("audit").jsonArray
        require(decisions.isNotEmpty() && decisions.size<=MAX_DECISIONS)
        var revision=0L;var last:List<String?>?=null
        for(value in decisions) {
            val decision=row(value);require(decision.take(5)==consent.take(5))
            revision++;require(number(decision[5])==revision)
            if(revision==1L) require(decision[12]==RiskAlertConsentAction.USER_DECISION.name)
            if(decision[12]!=RiskAlertConsentAction.USER_DECISION.name) {
                val previous=requireNotNull(last)
                require(previous[6]=="1" && previous.subList(7,10)==decision.subList(7,10))
            }
            last=decision
        }
        require(number(consent[5])==revision && last==consent)
        val key=canonicalFields(listOf("risk-consent-history-v1")+consent.take(5).map {requireNotNull(it)}+revision.toString())
        return RiskConsentHistoryOrigin(number(consent[0]),number(consent[1]),number(consent[2]),number(consent[3]),
            DiseaseRiskModelType.valueOf(requireNotNull(consent[4])),revision,key)
    }
}
