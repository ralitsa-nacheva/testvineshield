package com.rncoding.testvineshield.core.data.disease_risk.alerts

import kotlinx.serialization.json.*

internal data class RiskAlertHistoryOrigin(val ownerId: Long, val streamKey: String)

/** Inert origin snapshot. No SQL, local ID rebinding or live cursor restoration. */
internal object RiskAlertHistoryCodec {
    const val MAX_BYTES=4*1024*1024
    private val fields=listOf("stream","receipts","episodes","audit")
    fun encode(stream: List<String?>, receipts: List<List<String?>>, episodes: List<List<String?>>, audit: List<List<String?>>): String {
        fun row(value: List<String?>)=JsonArray(value.map { it?.let(::JsonPrimitive) ?: JsonNull })
        val body=buildJsonObject {
            put("version",1);put("stream",row(stream))
            put("receipts",JsonArray(receipts.map(::row)));put("episodes",JsonArray(episodes.map(::row)))
            put("audit",JsonArray(audit.map(::row)))
        }.toString()
        validate(body);return body
    }
    fun validate(body: String): RiskAlertHistoryOrigin {
        require(body.length<=MAX_BYTES && body.encodeToByteArray(throwOnInvalidSequence=true).size<=MAX_BYTES)
        // Bound nesting BEFORE generic JSON parsing; nested local-codec payloads are escaped strings.
        var depth=0;var quoted=false;var escaped=false
        for(c in body) {
            if(quoted) { if(escaped) escaped=false else if(c=='\\') escaped=true else if(c=='"') quoted=false }
            else when(c) { '"' -> quoted=true; '{','[' -> { depth++;require(depth<=8) }; '}',']' -> { depth--;require(depth>=0) } }
        }
        require(!quoted && depth==0)
        val root=Json.parseToJsonElement(body).jsonObject
        require(root.keys.toList()==listOf("version")+fields && root.getValue("version").toString()=="1" && root.toString()==body)
        fun row(element: JsonElement, size: Int): List<String?> {
            val values=element.jsonArray;require(values.size==size)
            return values.map { if(it==JsonNull) null else it.jsonPrimitive.also { p -> require(p.isString) }.content }
        }
        fun rows(name: String,size: Int)=root.getValue(name).jsonArray.also { require(it.size<=100_000) }.map { row(it,size) }
        fun number(value:String?,positive:Boolean=true):Long {
            val n=requireNotNull(value).toLong();require(n.toString()==value && if(positive) n>0 else n>=0);return n
        }
        val stream=row(root.getValue("stream"),8);require(stream.none { it==null })
        val state=RiskAlertJournalCodec.decodeState(requireNotNull(stream[7]));val scope=state.scope
        require(stream[0]==scope.canonicalKey && number(stream[1])==scope.ownerId && number(stream[2])==scope.vineyardId &&
            number(stream[3])==scope.blockId && number(stream[4])==scope.diseaseId && stream[6]==state.latest.canonicalKey)
        val revision=number(stream[5])
        val receiptKeys=HashSet<String>()
        for(r in rows("receipts",9)) {
            require(r.take(8).none { it==null } && r[0]==scope.canonicalKey)
            val a=RiskAlertJournalCodec.decodeAssessment(requireNotNull(r[6]));val e=a.evidence
            require(e.scope==scope && r[1]==a.canonicalKey && receiptKeys.add(a.canonicalKey) && r[2]==e.canonicalKey &&
                r[3]==e.inputFingerprint && number(r[4],false)==e.window.startInclusive && number(r[5],false)==e.window.endExclusive)
            require(requireNotNull(r[7]).encodeToByteArray(throwOnInvalidSequence=true).size<=1_048_576)
            if(r[8]!=null) number(r[8]) // Origin evaluation reference; never rebound to a destination evaluation.
        }
        require(state.latest.canonicalKey in receiptKeys)
        val episodes=HashSet<Long>();var currentFound=state.episode==null
        for(r in rows("episodes",5)) {
            require(r.none { it==null } && r[0]==scope.canonicalKey)
            val e=RiskAlertJournalCodec.decodeEpisode(requireNotNull(r[4]))
            require(e.firstEvidence.scope==scope && e.supportingEvidence.scope==scope &&
                number(r[1])==e.number && episodes.add(e.number) && e.number<=state.episodeCount &&
                number(r[2])==e.revision && r[3]==e.status.name)
            require(e.firstEvidence.canonicalKey.isNotEmpty())
            if(e.number==state.episode?.number) { require(r[4]==RiskAlertJournalCodec.encodeEpisode(state.episode));currentFound=true }
        }
        require(currentFound && episodes.size.toLong()==state.episodeCount)
        val auditIds=HashSet<Long>();var previous=0L
        for(r in rows("audit",7)) {
            require(r.none { it==null } && r[1]==scope.canonicalKey)
            val id=number(r[0]);require(id>previous && auditIds.add(id));previous=id
            number(r[2]);number(r[3],false)
            val action=requireNotNull(r[4]);require(action in setOf("CURSOR_ONLY","CREATED","UPDATED","RESOLVED","INVALIDATED","REPLACED","REVIEWED") ||
                action in setOf("INVALIDATE:EVIDENCE_REVISED","INVALIDATE:COVERAGE_GAP","INVALIDATE:CONFIGURATION_CHANGED","INVALIDATE:WEATHER_REPLACED","INVALIDATE:MODEL_CHANGED","INVALIDATE:SCOPE_REMOVED"))
            require(r[5] in receiptKeys && number(r[6])<=revision)
        }
        require(auditIds.isNotEmpty())
        return RiskAlertHistoryOrigin(scope.ownerId,scope.canonicalKey)
    }
}
