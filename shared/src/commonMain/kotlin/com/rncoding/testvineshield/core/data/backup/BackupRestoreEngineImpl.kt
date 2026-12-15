package com.rncoding.testvineshield.core.data.backup

import androidx.room.immediateTransaction
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.room.PooledConnection
import com.rncoding.testvineshield.core.data.local.database.VineshieldDatabase
import com.rncoding.testvineshield.core.data.backup.crypto.BackupEnvelopeCipher
import com.rncoding.testvineshield.core.domain.auth.AuthSessionCoordinator
import com.rncoding.testvineshield.core.domain.auth.AuthState
import com.rncoding.testvineshield.core.domain.backup.*
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Append-only import. All identifiers come from the compiled policy; all values are bound. */
class BackupRestoreEngineImpl internal constructor(
    private val database: VineshieldDatabase,
    private val authState: kotlinx.coroutines.flow.StateFlow<AuthState>,
    private val codec: BackupArchiveCodec,
    private val clock: AppClock
) : BackupRestoreEngine {
    constructor(database: VineshieldDatabase, auth: AuthSessionCoordinator, codec: BackupArchiveCodec, clock: AppClock) :
        this(database, auth.authState, codec, clock)
    private val issuer = Any()
    private class Ticket(val issuer: Any, val session: AuthState.Authenticated, val issuedAt: Long,
        val data: ValidatedBackupImport) : StagedBackupImport() {
        override val preview = data.preview
        val mutex = Mutex()
        var consumed = false
    }
    private class Abort(val error: AppError) : RuntimeException()
    private fun abort(reason: BackupImportFailure): Nothing = throw Abort(BackupImportError(reason))

    override suspend fun stage(envelope: ByteArray, passphrase: CharArray): Result<StagedBackupImport, AppError> = withContext(Dispatchers.Default) {
        val session = authState.value as? AuthState.Authenticated
            ?: return@withContext Result.Error(AuthError.NoActiveSession)
        if (envelope.size > BackupEnvelopeCipher.MAX_ENVELOPE) return@withContext Result.Error(BackupError(BackupFailure.TooLarge))
        if (passphrase.size > 1024) return@withContext Result.Error(BackupError(BackupFailure.InvalidPassphrase))
        val bytes = envelope.copyOf(); val secret = passphrase.copyOf()
        try {
            val opened = codec.open(bytes, secret)
            val snapshot = opened.copy(tables=opened.tables.map { table -> table.copy(columns=table.columns.toList(), rows=table.rows.map { it.toList() }) })
            val context = currentCoroutineContext()
            val data = BackupImportValidation.validate(snapshot) { context.ensureActive() }
            authorized(session)
            // Preflight is read-only. Repeat all destination checks under the writer lock on commit.
            database.useReaderConnection { destinationCheck(it, data, session.user.userId) }
            authorized(session)
            Result.Success(Ticket(issuer, session, clock.nowMillis(), data))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Abort) { Result.Error(failure.error) }
        catch (failure: BackupCipherException) { Result.Error(BackupError(when(failure.reason) {
            BackupCipherFailure.InvalidPassphrase -> BackupFailure.InvalidPassphrase
            BackupCipherFailure.TooLarge -> BackupFailure.TooLarge
            BackupCipherFailure.CannotOpen -> BackupFailure.CannotOpen
            BackupCipherFailure.InvalidFormat -> BackupFailure.InvalidData
            BackupCipherFailure.ProviderUnavailable -> BackupFailure.Unavailable
        })) }
        catch (failure: BackupPayloadException) { Result.Error(BackupError(if(failure.reason == BackupPayloadFailure.TooLarge) BackupFailure.TooLarge else BackupFailure.InvalidData)) }
        catch (_: IllegalArgumentException) { Result.Error(BackupError(BackupFailure.InvalidData)) }
        catch (_: BackupSnapshotException) { Result.Error(BackupError(BackupFailure.InvalidData)) }
        catch (_: Exception) { Result.Error(BackupImportError(BackupImportFailure.Unavailable)) }
        finally { secret.fill('\u0000'); bytes.fill(0) }
    }

    override suspend fun commit(staged: StagedBackupImport, acknowledgeLegacyCatalogue: Boolean): Result<BackupImportOutcome, AppError> = withContext(Dispatchers.Default) {
        val ticket=staged as? Ticket
        if (ticket == null || ticket.issuer !== issuer) return@withContext Result.Error(BackupImportError(BackupImportFailure.Expired))
        ticket.mutex.withLock {
            if (ticket.consumed) return@withLock Result.Error(BackupImportError(BackupImportFailure.Expired))
            // Once attempted, even cancellation/failure requires a fresh authenticated preview.
            ticket.consumed=true
            try {
                fun checkSession() { authorized(ticket.session); val now=clock.nowMillis()
                    if (now < ticket.issuedAt || now-ticket.issuedAt > PREVIEW_TTL_MILLIS) abort(BackupImportFailure.Expired) }
                checkSession()
                if (ticket.data.legacy && !acknowledgeLegacyCatalogue) abort(BackupImportFailure.LegacyAcknowledgement)
                val context=currentCoroutineContext()
                val outcome=database.useWriterConnection { connection -> connection.immediateTransaction {
                    checkSession(); context.ensureActive()
                    val workspace=destinationCheck(this, ticket.data, ticket.session.user.userId)
                    val mappings=mutableMapOf<String, Map<Long,Long>>()
                    val insertedBuiltIns=mutableSetOf<Pair<String,Long>>()
                    val specs=BackupTablePolicy.tables.associateBy { it.name }
                    suspend fun nextId(spec: BackupTableSpec): Long = usePrepared("SELECT MAX(COALESCE((SELECT MAX(\"${spec.primaryKey.single()}\") FROM \"${spec.name}\"),0),COALESCE((SELECT seq FROM sqlite_sequence WHERE name=?1),0))") {
                        it.bindText(1,spec.name); check(it.step()); val max=it.getLong(0); if(max==Long.MAX_VALUE) abort(BackupImportFailure.Unavailable); max+1
                    }
                    // Allocate every surrogate identity before inserting any graph rows.
                    for (spec in specs.values.filter { it.primaryKey.size==1 && it.references.none { r -> r.column==it.primaryKey.single() } && it.name!="workspace" }) {
                        val pk=spec.primaryKey.single(); var next: Long? = null
                        val map=mutableMapOf<Long,Long>()
                        for (row in ticket.data.rows.getValue(spec.name)) {
                            context.ensureActive(); checkSession()
                            val old=row.long(pk)
                            val existing=if(spec.name in setOf("disease","symptom") && row.builtIn()) findBuiltIn(this, spec, row) else null
                            if(existing != null) map[old]=existing
                            else {
                                val allocated=next ?: nextId(spec)
                                if(allocated<=0) abort(BackupImportFailure.Unavailable)
                                map[old]=allocated
                                if(spec.name in setOf("disease","symptom") && row.builtIn()) insertedBuiltIns.add(spec.name to old)
                                next=if(allocated==Long.MAX_VALUE) 0 else allocated+1
                            }
                        }
                        mappings[spec.name]=map
                    }
                    mappings["workspace"]=ticket.data.rows.getValue("workspace").associate { it.long("workspace_id") to workspace }
                    mappings["spray_application"]=mappings.getValue("activity")
                    mappings["weather_history_source"]=mappings.getValue("weather_history")
                    mappings["weather_source"]=mappings.getValue("vineyard")
                    var inserted=0
                    val complete=mutableSetOf("workspace")
                    val remaining=specs.values.filter { it.name!="workspace" }.toMutableList()
                    while(remaining.isNotEmpty()) {
                        val spec=remaining.firstOrNull { it.references.all { r -> r.table in complete } } ?: abort(BackupImportFailure.Unavailable)
                        for (source in ticket.data.rows.getValue(spec.name)) {
                            context.ensureActive(); checkSession()
                            if(spec.name in setOf("disease","symptom") && source.builtIn() && (spec.name to source.long(spec.primaryKey.single())) !in insertedBuiltIns) continue
                            val row=source.toMutableMap()
                            if(spec.primaryKey.size==1 && spec.references.none { it.column==spec.primaryKey.single() }) {
                                val pk=spec.primaryKey.single(); row[pk]=BackupValue.Integer(mappings.getValue(spec.name).getValue(source.long(pk)))
                            }
                            for(ref in spec.references) if(source[ref.column]!=BackupValue.Null) row[ref.column]=BackupValue.Integer(mappings.getValue(ref.table).getValue(source.long(ref.column)))
                            if(spec.name=="weather_history_archive") row["row_json"]=BackupImportValidation.remapArchive(row)
                            if(spec.name=="vineyard") row["user_id"]=BackupValue.Integer(ticket.session.user.userId)
                            if(spec.name in setOf("disease","symptom")) row["workspace_id"]=if(source.builtIn()) BackupValue.Null else BackupValue.Integer(workspace)
                            if(spec.name=="disease_symptom_cross_ref") {
                                val exists=usePrepared("SELECT 1 FROM disease_symptom_cross_ref WHERE disease_id=?1 AND symptom_id=?2") {
                                    it.bindLong(1,row.long("disease_id")); it.bindLong(2,row.long("symptom_id")); it.step()
                                }
                                if(exists) continue // Validated canonical protected relationship; never merge custom records.
                            }
                            insert(this,spec,row); inserted++
                            // Replace only automatic rows belonging to the brand-new imported parent.
                            if(spec.name=="vineyard") usePrepared("DELETE FROM weather_source WHERE vineyard_id=?1") { it.bindLong(1,row.long("vineyard_id")); it.step() }
                            if(spec.name=="block") usePrepared("DELETE FROM block_stage_observation WHERE block_id=?1") { it.bindLong(1,row.long("block_id")); it.step() }
                        }
                        complete.add(spec.name); remaining.remove(spec)
                    }
                    usePrepared("PRAGMA foreign_key_check") { if(it.step()) abort(BackupImportFailure.Unavailable) }
                    context.ensureActive(); checkSession()
                    BackupImportOutcome(ticket.preview.vineyardCount, inserted)
                } }
                // Raw prepared writes must also wake existing Room Flow collectors.
                // The transaction has committed: notification failure cannot be reported as a rolled-back import.
                runCatching { database.invalidationTracker.refreshAsync() }
                Result.Success(outcome)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Abort) { Result.Error(failure.error) }
            catch (_: Exception) { Result.Error(BackupImportError(BackupImportFailure.Unavailable)) }
        }
    }

    private fun authorized(session: AuthState.Authenticated) {
        if(authState.value !== session) throw Abort(AuthError.NoActiveSession)
    }
    private suspend fun destinationCheck(connection: PooledConnection, data: ValidatedBackupImport, owner: Long): Long {
        connection.usePrepared("PRAGMA user_version") { check(it.step()); if(it.getLong(0)!=BackupTablePolicy.ROOM_VERSION.toLong()) abort(BackupImportFailure.Unavailable) }
        connection.usePrepared("PRAGMA foreign_keys") { check(it.step()); if(it.getLong(0)!=1L) abort(BackupImportFailure.Unavailable) }
        val names=connection.usePrepared("SELECT name FROM sqlite_master WHERE type='table' AND name NOT GLOB 'sqlite_*'") { statement ->
            buildSet { while(statement.step()) add(statement.getText(0)) }
        } - setOf("room_master_table","android_metadata")
        if(names != BackupTablePolicy.tables.map { it.name }.toSet()+BackupTablePolicy.excluded) abort(BackupImportFailure.Unavailable)
        val workspace=connection.usePrepared("SELECT w.workspace_id FROM workspace w JOIN user u ON u.user_id=w.owner_user_id WHERE u.user_id=?1") {
            it.bindLong(1,owner); if(!it.step()) throw Abort(AuthError.NoActiveSession)
            val id=it.getLong(0); if(it.step()) abort(BackupImportFailure.Unavailable); id
        }
        for (spec in BackupTablePolicy.tables) {
            val actual=connection.usePrepared("PRAGMA table_info(\"${spec.name}\")") { buildSet { while(it.step()) add(it.getText(1)) } }
            if(actual!=spec.columns.toSet()) abort(BackupImportFailure.Unavailable)
            if(spec.name in setOf("disease","symptom")) for(row in data.rows.getValue(spec.name)) {
                if(row.builtIn()) findBuiltIn(connection,spec,row)
                else if(row["code"]!=BackupValue.Null) connection.usePrepared("SELECT 1 FROM \"${spec.name}\" WHERE workspace_id=?1 AND code=?2") {
                    it.bindLong(1,workspace); it.bindText(2,row.text("code")); if(it.step()) abort(BackupImportFailure.Conflict)
                }
            }
        }
        return workspace
    }
    private suspend fun findBuiltIn(connection: PooledConnection, spec: BackupTableSpec, source: ImportRow): Long? =
        connection.usePrepared("SELECT ${spec.columns.joinToString(",") { "\"$it\"" }} FROM \"${spec.name}\" WHERE is_predefined=1 AND code=?1") { statement ->
            statement.bindText(1,source.text("code"))
            if(!statement.step()) null else {
                val pk=spec.primaryKey.single(); val id=statement.getLong(spec.columns.indexOf(pk)); if(id<=0) abort(BackupImportFailure.Unavailable)
                for ((i,column) in spec.columns.withIndex()) if(column!=pk) {
                    val expected=if(column=="workspace_id") BackupValue.Null else source.getValue(column)
                    val same=when(expected) {
                        BackupValue.Null -> statement.isNull(i)
                        is BackupValue.Integer -> statement.getColumnType(i)==1 && statement.getLong(i)==expected.value
                        is BackupValue.Text -> statement.getColumnType(i)==3 && statement.getText(i)==expected.value
                        is BackupValue.Real -> statement.getColumnType(i)==2 && statement.getDouble(i)==expected.value
                    }
                    if(!same) abort(BackupImportFailure.Unavailable)
                }
                if(statement.step()) abort(BackupImportFailure.Unavailable)
                id
            }
        }
    private suspend fun insert(connection: PooledConnection, spec: BackupTableSpec, row: ImportRow) {
        val sql="INSERT INTO \"${spec.name}\" (${spec.columns.joinToString(",") { "\"$it\"" }}) VALUES (${spec.columns.indices.joinToString(",") { "?${it+1}" }})"
        connection.usePrepared(sql) { statement ->
            spec.columns.forEachIndexed { index,column -> when(val value=row.getValue(column)) {
                BackupValue.Null -> statement.bindNull(index+1)
                is BackupValue.Integer -> statement.bindLong(index+1,value.value)
                is BackupValue.Real -> statement.bindDouble(index+1,value.value)
                is BackupValue.Text -> statement.bindText(index+1,value.value)
            } }; statement.step()
        }
    }
    companion object { const val PREVIEW_TTL_MILLIS=10L*60*1000 }
}
