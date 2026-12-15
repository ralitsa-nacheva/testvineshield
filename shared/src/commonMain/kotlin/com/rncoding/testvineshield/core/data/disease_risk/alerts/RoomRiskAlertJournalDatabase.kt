package com.rncoding.testvineshield.core.data.disease_risk.alerts

import androidx.room.RoomDatabase
import androidx.room.PooledConnection
import androidx.room.useWriterConnection
import androidx.room.immediateTransaction
import androidx.sqlite.SQLiteStatement

/** Not registered in DI until the schema/protected-upgrade/capture path is qualified. Does not install tables. */
internal class RoomRiskAlertJournalDatabase(private val database: RoomDatabase) : RiskAlertJournalDatabase {
    override suspend fun <T> transaction(block: suspend RiskAlertJournalSql.() -> T): T =
        database.useWriterConnection { connection -> connection.immediateTransaction {
            block(RoomJournalSql(this))
        } }
}
private class RoomJournalSql(private val connection: PooledConnection) : RiskAlertJournalSql {
    override suspend fun <T> statement(sql: String, block: (SQLiteStatement) -> T): T =
        connection.usePrepared(sql) { block(it) }
}
