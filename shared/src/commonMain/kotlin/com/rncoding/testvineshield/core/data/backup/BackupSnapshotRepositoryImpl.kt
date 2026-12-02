package com.rncoding.testvineshield.core.data.backup

import androidx.room.deferredTransaction
import androidx.room.useReaderConnection
import com.rncoding.testvineshield.core.data.local.database.VineshieldDatabase
import com.rncoding.testvineshield.core.domain.backup.*
import com.rncoding.testvineshield.core.domain.error.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class BackupSnapshotLimits(
    val rows: Int = 100_000,
    val cells: Long = 2_000_000,
    val textBytes: Long = 32L * 1024 * 1024,
    val singleTextBytes: Int = 256 * 1024
) {
    init { require(rows > 0 && cells > 0 && textBytes > 0 && singleTextBytes > 0) }
}

/** One read transaction, explicit schema allowlist and no SQL derived from user input. */
class BackupSnapshotRepositoryImpl internal constructor(
    private val database: VineshieldDatabase,
    private val limits: BackupSnapshotLimits
) : BackupSnapshotRepository {
    constructor(database: VineshieldDatabase) : this(database, BackupSnapshotLimits())

    override suspend fun capture(ownerId: Long, capturedAtMillis: Long): Result<OwnedBackupSnapshot, AppError> = withContext(Dispatchers.Default) { try {
        require(ownerId > 0)
        val context = currentCoroutineContext()
        var rows = 0
        var cells = 0L
        var textBytes = 0L
        val snapshot = database.useReaderConnection { connection ->
            connection.deferredTransaction {
                val version = usePrepared("PRAGMA user_version") { statement ->
                    check(statement.step()); statement.getLong(0)
                }
                snapshotCheck(version == BackupTablePolicy.ROOM_VERSION.toLong(), BackupSnapshotFailure.Schema)
                val names = usePrepared("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT GLOB 'sqlite_*'") { statement ->
                    buildSet { while (statement.step()) add(statement.getText(0)) }
                } - setOf("room_master_table", "android_metadata")
                snapshotCheck(names == BackupTablePolicy.tables.map { it.name }.toSet() + BackupTablePolicy.excluded,
                    BackupSnapshotFailure.Schema)
                val ownerExists = usePrepared("SELECT 1 FROM user WHERE user_id = ?1") { statement ->
                    statement.bindLong(1, ownerId); statement.step()
                }
                snapshotCheck(ownerExists, BackupSnapshotFailure.MissingOwner)
                val unresolved = usePrepared("""
                    SELECT EXISTS(SELECT 1 FROM disease WHERE is_predefined = 0 AND workspace_id IS NULL)
                    OR EXISTS(SELECT 1 FROM symptom WHERE is_predefined = 0 AND workspace_id IS NULL)
                """.trimIndent()) { statement -> check(statement.step()); statement.getLong(0) != 0L }
                snapshotCheck(!unresolved, BackupSnapshotFailure.UnresolvedCatalogueOwnership)
                val tables = BackupTablePolicy.tables.map { spec ->
                    context.ensureActive()
                    val actualColumns = usePrepared("PRAGMA table_info(\"${spec.name}\")") { statement ->
                        buildSet { while (statement.step()) add(statement.getText(1)) }
                    }
                    snapshotCheck(actualColumns == spec.columns.toSet(), BackupSnapshotFailure.Schema)
                    // LIMIT is a trusted configured integer, not archive/user SQL. Never return partial data.
                    val tableRows: List<List<BackupValue>> = usePrepared(spec.selectSql + " LIMIT ${limits.rows.toLong() + 1}") { statement ->
                        if (spec.ownerBound) statement.bindLong(1, ownerId)
                        buildList {
                            while (statement.step()) {
                                context.ensureActive()
                                rows++
                                cells += spec.columns.size
                                snapshotCheck(rows <= limits.rows && cells <= limits.cells, BackupSnapshotFailure.Limit)
                                add(List(spec.columns.size) { column ->
                                    when (statement.getColumnType(column)) {
                                        1 -> BackupValue.Integer(statement.getLong(column))
                                        2 -> BackupValue.Real(statement.getDouble(column)).also {
                                            snapshotCheck(it.value.isFinite(), BackupSnapshotFailure.UnsupportedValue)
                                        }
                                        3 -> {
                                            val text = statement.getText(column)
                                            snapshotCheck(text.length <= limits.singleTextBytes, BackupSnapshotFailure.Limit)
                                            val bytes = text.encodeToByteArray().size
                                            textBytes += bytes
                                            snapshotCheck(bytes <= limits.singleTextBytes && textBytes <= limits.textBytes,
                                                BackupSnapshotFailure.Limit)
                                            BackupValue.Text(text)
                                        }
                                        5 -> BackupValue.Null
                                        else -> throw BackupSnapshotException(BackupSnapshotFailure.UnsupportedValue)
                                    }
                                })
                            }
                        }
                    }
                    BackupTable(spec.name, spec.columns, tableRows)
                }
                OwnedBackupSnapshot(payloadVersion = 2, sourceRoomVersion = version.toInt(), sourceOwnerId = ownerId,
                    capturedAtMillis = capturedAtMillis, tables = tables)
            }
        }
        context.ensureActive()
        BackupSnapshotValidation.validate(snapshot) { context.ensureActive() }
        Result.Success(snapshot)
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (error: BackupSnapshotException) {
        if (error.reason == BackupSnapshotFailure.UnresolvedCatalogueOwnership)
            Result.Error(BackupError(BackupFailure.CatalogueOwnership))
        else Result.Error(DatabaseError.Unknown(DatabaseError.Operation.READ, error))
    }
    catch (error: Exception) { Result.Error(DatabaseError.Unknown(DatabaseError.Operation.READ, error)) }
    }
}
