package com.rncoding.testvineshield.core.data.disease_risk.alerts
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
/** Records only a window actually selected by the trusted factory; never guesses a failure window. */
internal class RiskInputWindowTrace:AbstractCoroutineContextElement(Key) {
 companion object Key:CoroutineContext.Key<RiskInputWindowTrace>
 var window:Pair<Long,Long>?=null;private set
 fun record(start:Long,end:Long) {require(start>=0 && end>start);check(window==null || window==(start to end));window=start to end}
}
