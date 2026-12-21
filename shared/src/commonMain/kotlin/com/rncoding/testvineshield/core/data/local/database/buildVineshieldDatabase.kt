package com.rncoding.testvineshield.core.data.local.database

import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_3_4
import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_2_3
import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_1_2
import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_4_5
import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_6_7
import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_5_6
import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_7_8
import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_8_9
import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_9_10
import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_10_11
import com.rncoding.testvineshield.core.data.local.database.migrations.WEATHER_SOURCE_CALLBACK
import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_11_12
import com.rncoding.testvineshield.core.data.local.database.migrations.BLOCK_STAGE_HISTORY_CALLBACK
import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_12_13
import com.rncoding.testvineshield.core.data.local.database.migrations.WORKSPACE_CALLBACK
import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_13_14
import com.rncoding.testvineshield.core.data.local.database.migrations.LEGACY_CATALOGUE_CALLBACK
import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_14_15
import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_15_16
import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_16_17
import com.rncoding.testvineshield.core.data.local.database.migrations.RISK_CONSENT_CALLBACK
import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_17_18
import com.rncoding.testvineshield.core.data.local.database.migrations.RISK_ATTEMPT_CALLBACK
import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_18_19
import com.rncoding.testvineshield.core.data.local.database.migrations.RISK_FAILURE_CALLBACK
import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_19_20
import com.rncoding.testvineshield.core.data.local.database.migrations.CONTEXT_CLEANUP_CALLBACK
import androidx.sqlite.SQLiteDriver
import androidx.room.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

fun buildVineshieldDatabase(
    builder: RoomDatabase.Builder<VineshieldDatabase>,
    driver: SQLiteDriver = BundledSQLiteDriver()
): VineshieldDatabase {

    return builder
        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20)
        .addCallback(RISK_FAILURE_CALLBACK)
        .addCallback(RISK_ATTEMPT_CALLBACK)
        .addCallback(RISK_CONSENT_CALLBACK)
        .addCallback(WORKSPACE_CALLBACK)
        .addCallback(LEGACY_CATALOGUE_CALLBACK)
        .addCallback(WEATHER_SOURCE_CALLBACK)
        .addCallback(CONTEXT_CLEANUP_CALLBACK)
        .addCallback(BLOCK_STAGE_HISTORY_CALLBACK)
        .setDriver(driver)
        .setQueryCoroutineContext(
            Dispatchers.IO
        )
        .build()
}