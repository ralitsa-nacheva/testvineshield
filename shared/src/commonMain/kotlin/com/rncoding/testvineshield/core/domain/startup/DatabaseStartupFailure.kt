package com.rncoding.testvineshield.core.domain.startup

/** Stable, secret-free recovery categories. Codes are references, never paths or exception text. */
enum class DatabaseStartupIssue(val code:String) {
    StorageAccess("DB-01"), KeyAccess("DB-02"), Interrupted("DB-03"),
    InconsistentState("DB-04"), Verification("DB-05"), Unexpected("DB-06")
}
class DatabaseStartupFailure(val issue:DatabaseStartupIssue) :
    IllegalStateException("Protected database startup stopped [${issue.code}].")

/** Handles wrapping by DI/coroutine boundaries without exposing the original Throwable to UI. */
fun databaseStartupIssue(error:Throwable):DatabaseStartupIssue? {
    var current:Throwable?=error
    repeat(16) {
        val value=current ?: return null
        if(value is DatabaseStartupFailure) return value.issue
        current=value.cause
    }
    return null
}
