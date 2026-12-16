package com.rncoding.testvineshield.core.data.disease_risk.alerts

import androidx.room.*

internal interface RiskSnapshotTransactions {
    suspend fun <T> read(block:suspend(RiskAlertJournalSql)->T):T
    suspend fun <T> write(block:suspend(RiskAlertJournalSql)->T):T
}
internal class RoomRiskSnapshotTransactions(private val database:RoomDatabase):RiskSnapshotTransactions {
    override suspend fun <T> read(block:suspend(RiskAlertJournalSql)->T):T =
        database.useReaderConnection { c -> c.deferredTransaction { block(RoomJournalSql(this)) } }
    override suspend fun <T> write(block:suspend(RiskAlertJournalSql)->T):T =
        database.useWriterConnection { c -> c.immediateTransaction { block(RoomJournalSql(this)) } }
}
