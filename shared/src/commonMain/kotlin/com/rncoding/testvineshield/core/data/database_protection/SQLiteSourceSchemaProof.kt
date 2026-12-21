package com.rncoding.testvineshield.core.data.database_protection

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class SourceTableSchema(
    val columns: List<List<String?>>,
    val foreignKeys: List<List<List<String?>>>,
    val indices: Map<String,List<List<String?>>>
)
internal data class SourceSchemaSnapshot(
    val version: Long,
    val tables: Map<String,SourceTableSchema>,
    val triggers: List<List<String?>>,
    val views: List<List<String?>>,
    val identity: List<List<String?>>
)

/** Metadata only; no source rows, DDL execution, writes, key generation or disk reference creation. */
internal class SQLiteSourceSchemaProof(private val canonical: suspend ()->SourceSchemaSnapshot) {
    private val canonicalLock=Mutex()
    private var cached: SourceSchemaSnapshot?=null
    suspend fun verify(source: SQLiteConnection): Boolean {
        currentCoroutineContext().ensureActive()
        val version=source.prepare("PRAGMA user_version").use { check(it.step());it.getLong(0) }
        if(version !in 14L..20L) return false
        var transaction=false
        var failure: Throwable? = null
        val observed=try {
            source.execSQL("BEGIN DEFERRED");transaction=true
            source.prepare("PRAGMA integrity_check").use { if(!it.step() || it.getText(0)!="ok" || it.step()) return false }
            source.prepare("PRAGMA foreign_key_check").use { if(it.step()) return false }
            sourceSchemaSnapshot(source)
        } catch(error: Throwable) { failure=error;throw error }
        finally { if(transaction) try { source.execSQL("ROLLBACK") } catch(error: Exception) { if(failure==null) throw error } }
        if(observed.version !in 14L..20L) return false
        val expected=canonicalSnapshot()
        val withoutFailures=if(observed.version<19L)expected.tables.filterKeys {it!="risk_input_failure"} else expected.tables
        val withoutAttempts=if(observed.version<18L) withoutFailures.filterKeys {it!="risk_alert_attempt"} else withoutFailures
        val withoutConsent=withoutAttempts.filterKeys { it !in CONSENT_TABLES }
        val projected=when { observed.version<16L -> withoutConsent.filterKeys { it !in ALERT_TABLES }; observed.version==16L -> withoutConsent; else -> withoutAttempts }
        val contextTriggers=if(observed.version<20L) legacyContextTriggers(expected) else expected.triggers
        val triggers=if(observed.version<17L) contextTriggers.filterNot { it.firstOrNull() in com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertConsentRevocationSchema.names } else contextTriggers
        currentCoroutineContext().ensureActive()
        val expectedTables=if(observed.version==14L) projected.mapValues { (name,table) ->
            if(name!="occurrence_symptom_cross_ref") table else table.copy(
                columns=table.columns.map { column ->
                    // The reviewed14→15 delta adds observed_at to the existing primary key only.
                    if(column[0]=="observed_at") column.toMutableList().also { it[4]="0" } else column
                },
                indices=table.indices.mapValues { (index,rows) ->
                    if(index=="pk") rows.filterNot { it.size==4 && it[1]=="observed_at" } else rows
                }
            )
        } else projected
        if(observed.tables!=expectedTables || observed.triggers!=triggers || observed.views!=expected.views) return false
        return if(observed.version==20L) observed.identity==expected.identity else {
            // Old identity is not authentication; structural14/15/16 proof plus final generated Room migration
            // validation is required. Do not invent a hash for a historical schema.
            observed.identity.size==1 && observed.identity[0][0]=="42" &&
                observed.identity[0][1]?.matches(Regex("[0-9a-f]{32}"))==true
        }
    }
    suspend fun canonicalSnapshot(): SourceSchemaSnapshot = canonicalLock.withLock {
        cached ?: canonical().also {
            check(it.version==20L) { "Canonical schema version is unsupported." }
            legacyContextTriggers(it)
            check(it.tables.keys.containsAll(ALERT_TABLES+CONSENT_TABLES+setOf("risk_alert_attempt","risk_input_failure")))
            currentCoroutineContext().ensureActive();cached=it
        }
    }
    private companion object {
        val CONSENT_TABLES=setOf("risk_alert_consent","risk_alert_consent_audit")
        val ALERT_TABLES=setOf("risk_alert_stream","risk_alert_receipt","risk_alert_episode","risk_alert_audit","risk_alert_archive")
    }
}

/** Strict, bounded metadata contract. Conservative differences stop safely instead of normalizing SQL. */
internal fun sourceSchemaSnapshot(c: SQLiteConnection): SourceSchemaSnapshot {
    var cells=0;var characters=0L
    fun read(sql:String): List<List<String?>> = c.prepare(sql).use { s -> buildList {
        while(s.step()) {
            check(size<512) { "Schema metadata limit exceeded." }
            add(List(s.getColumnCount()) { col ->
                check(++cells<=100_000)
                if(s.isNull(col)) null else s.getText(col).also { value ->
                    check(value.length<=65_536);characters+=value.length;check(characters<=2_000_000)
                }
            })
        }
    } }
    fun quoted(name:String)="\"${name.replace("\"","\"\"")}\""
    val rowComparator=Comparator<List<String?>> { a,b ->
        var result=0
        for(i in 0 until minOf(a.size,b.size)) {
            result=compareValues(a[i],b[i]);if(result!=0) break
        }
        if(result!=0) result else a.size.compareTo(b.size)
    }
    fun ordered(rows:List<List<String?>>)=rows.sortedWith(rowComparator)
    val names=read("SELECT name FROM sqlite_schema WHERE type='table' AND name NOT GLOB 'sqlite_*' AND name!='room_master_table' ORDER BY name COLLATE BINARY")
    check(names.size<=64)
    val tables=names.associate { row ->
        val name=checkNotNull(row[0]);check(name.length<=128)
        val table=quoted(name)
        val columns=ordered(read("PRAGMA table_xinfo($table)").map { info ->
            check(info[6]=="0") { "Hidden schema columns are unsupported." }
            // Ignore physical column order; compare declared type, nullability, default and PK order.
            listOf(info[1],info[2]?.uppercase(),info[3],info[4]?.trim(),info[5])
        })
        val foreign=read("PRAGMA foreign_key_list($table)").groupBy { it[0] }.values.map { group ->
            group.sortedBy { it[1]?.toInt() }.map { it.drop(1) }
        }.sortedWith(Comparator { a,b ->
            var result=0
            for(i in 0 until minOf(a.size,b.size)) { result=rowComparator.compare(a[i],b[i]);if(result!=0) break }
            if(result!=0) result else a.size.compareTo(b.size)
        })
        val indices=read("PRAGMA index_list($table)").filter { it[3] in setOf("c","u","pk") }.associate { index ->
            val indexName=checkNotNull(index[1]);check(indexName.length<=256)
            val key=if(index[3]=="pk") "pk" else "${index[3]}:$indexName"
            key to (listOf(listOf(index[2],index[4])) + read("PRAGMA index_xinfo(${quoted(indexName)})")
                .filter { it[5]=="1" }.map { detail ->
                    check(detail[2]!=null) { "Expression indices are unsupported." }
                    listOf(detail[0],detail[2],detail[3],detail[4]?.uppercase())
                })
        }
        name to SourceTableSchema(columns,foreign,indices)
    }
    val triggers=read("SELECT name,tbl_name,sql FROM sqlite_schema WHERE type='trigger' ORDER BY name COLLATE BINARY")
    val views=read("SELECT name,sql FROM sqlite_schema WHERE type='view' ORDER BY name COLLATE BINARY")
    val identity=read("SELECT id,identity_hash FROM room_master_table ORDER BY id")
    val version=read("PRAGMA user_version").single().single()?.toLong() ?: error("Missing schema version.")
    return SourceSchemaSnapshot(version,tables,triggers,views,identity)
}
