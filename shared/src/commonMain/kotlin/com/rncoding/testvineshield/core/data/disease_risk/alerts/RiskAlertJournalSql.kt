package com.rncoding.testvineshield.core.data.disease_risk.alerts

import androidx.sqlite.SQLiteStatement

/** Transaction callback must roll back on every thrown exception/cancellation. No nested/raw BEGIN in the store. */
internal interface RiskAlertJournalDatabase {
    suspend fun <T> transaction(block: suspend RiskAlertJournalSql.() -> T): T
}
internal interface RiskAlertJournalSql {
    suspend fun <T> statement(sql: String, block: (SQLiteStatement) -> T): T
}
internal suspend fun RiskAlertJournalSql.execute(sql: String, vararg values: Any?) = statement(sql) {
    it.bindJournal(values); check(!it.step())
}
internal fun SQLiteStatement.bindJournal(values: Array<out Any?>) {
    values.forEachIndexed { index, value -> when (value) {
        null -> bindNull(index + 1)
        is String -> bindText(index + 1, value)
        is Long -> bindLong(index + 1, value)
        else -> error("Unsupported journal binding")
    } }
}
internal suspend fun RiskAlertJournalSql.changed(): Long = statement("SELECT changes()") { check(it.step()); it.getLong(0) }
