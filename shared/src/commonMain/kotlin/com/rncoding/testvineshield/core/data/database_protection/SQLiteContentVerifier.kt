package com.rncoding.testvineshield.core.data.database_protection

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class ContentVerification { Equal, Different, Invalid, Unsupported }

/**
 * Complete logical comparison, not a backup/account filter or a cipher/Room-schema validator.
 * Supply fresh dedicated connections (source opened read-only), with ALL writers excluded.
 * Pins both read snapshots; neither connection may already have a transaction/temp objects.
 * Caller owns/closes connections. Sorts cannot spill plaintext to disk (temp_store=MEMORY).
 * Kotlin retains at most one cell pair, bounded before getText/getBlob; SQLite may need sort memory.
 */
internal class SQLiteContentVerifier(private val maxCellBytes: Long = 1_048_576) {
    init { require(maxCellBytes in 1..16_777_216) }

    suspend fun compare(source: SQLiteConnection, candidate: SQLiteConnection): ContentVerification {
        require(source !== candidate)
        var sourceTransaction = false
        var candidateTransaction = false
        var failure: Throwable? = null
        try {
            for (connection in listOf(source, candidate)) {
                connection.prepare("SELECT sqlite_compileoption_used('TEMP_STORE=0')").use {
                    if (!it.step() || it.getLong(0) != 0L) return ContentVerification.Unsupported
                }
                connection.execSQL("PRAGMA temp_store=MEMORY")
                connection.prepare("PRAGMA temp_store").use {
                    if (!it.step() || it.getLong(0) != 2L) return ContentVerification.Unsupported
                }
                connection.execSQL("PRAGMA query_only=ON")
            }
            source.execSQL("BEGIN DEFERRED"); sourceTransaction = true
            candidate.execSQL("BEGIN DEFERRED"); candidateTransaction = true
            if (!valid(source) || !valid(candidate)) return ContentVerification.Invalid
            // DDL, triggers, indexes and Room identity are included, without logging any SQL/data.
            if (!sameRows(source, candidate, "SELECT type,name,tbl_name,sql,length(CAST(type AS BLOB)),length(CAST(name AS BLOB)),length(CAST(tbl_name AS BLOB)),length(CAST(sql AS BLOB)),CAST(type AS BLOB),CAST(name AS BLOB),CAST(tbl_name AS BLOB),CAST(sql AS BLOB) FROM sqlite_schema ORDER BY type COLLATE BINARY,name COLLATE BINARY", 4))
                return ContentVerification.Different
            for (pragma in listOf("user_version", "application_id", "auto_vacuum", "encoding")) {
                if (!sameRows(source, candidate, "PRAGMA $pragma")) return ContentVerification.Different
            }
            // Iterate schema cursor rather than materializing a table/row/value collection.
            source.prepare("SELECT name,length(CAST(name AS BLOB)) FROM sqlite_schema WHERE type='table' ORDER BY name COLLATE BINARY").use { tables ->
                while (tables.step()) {
                    currentCoroutineContext().ensureActive()
                    if (tables.getLong(1) > 1024) return ContentVerification.Unsupported
                    val table = quoted(tables.getText(0))
                    val columns = mutableListOf<String>()
                    val primary = mutableListOf<Pair<Int, String>>()
                    source.prepare("PRAGMA table_xinfo($table)").use { info ->
                        while (info.step()) {
                            if (columns.size >= 256 || info.getLong(6) != 0L) return ContentVerification.Unsupported
                            val name = info.getText(1)
                            if (name.length > 1024) return ContentVerification.Unsupported
                            columns += quoted(name)
                            if (info.getLong(5) > 0) primary += info.getLong(5).toInt() to quoted(name)
                        }
                    }
                    if (columns.isEmpty()) return ContentVerification.Unsupported
                    // Remaining columns break nullable/composite-key ties and preserve duplicate multiplicity.
                    val keys = primary.sortedBy { it.first }.map { it.second }
                    fun hasNullKey(connection: SQLiteConnection): Boolean = connection.prepare(
                        "SELECT 1 FROM $table WHERE ${keys.joinToString(" OR ") { "$it IS NULL" }} LIMIT 1"
                    ).use { it.step() }
                    val order = if (keys.isNotEmpty() && !hasNullKey(source) && !hasNullKey(candidate)) {
                        keys.joinToString(",") { "$it COLLATE BINARY" }
                    } else {
                        columns.joinToString(",") { "typeof($it) COLLATE BINARY,$it COLLATE BINARY" }
                    }
                    val lengths = columns.joinToString(",") { "length(CAST($it AS BLOB))" }
                    val rawText = columns.joinToString(",") { "CASE WHEN typeof($it)='text' THEN CAST($it AS BLOB) ELSE NULL END" }
                    val sql = "SELECT ${columns.joinToString(",")},$lengths,$rawText FROM $table ORDER BY $order"
                    if (!sameRows(source, candidate, sql, columns.size)) return ContentVerification.Different
                }
            }
            return ContentVerification.Equal
        } catch (_: UnsupportedCell) {
            return ContentVerification.Unsupported
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            // Attempt both rollbacks without replacing the original failure/cancellation.
            var rollbackFailure: Exception? = null
            for ((connection, started) in listOf(candidate to candidateTransaction, source to sourceTransaction)) {
                if (started) try { connection.execSQL("ROLLBACK") }
                catch (error: Exception) { if (rollbackFailure == null) rollbackFailure = error }
            }
            if (failure == null) rollbackFailure?.let { throw it }
        }
    }

    private suspend fun valid(connection: SQLiteConnection): Boolean {
        currentCoroutineContext().ensureActive()
        connection.prepare("PRAGMA integrity_check").use {
            if (!it.step() || it.getText(0) != "ok" || it.step()) return false
        }
        connection.prepare("PRAGMA foreign_key_check").use { if (it.step()) return false }
        return true
    }

    private suspend fun sameRows(a: SQLiteConnection, b: SQLiteConnection, sql: String, dataColumns: Int? = null): Boolean {
        return a.prepare(sql).use { left -> b.prepare(sql).use { right ->
            if (left.getColumnCount() != right.getColumnCount()) return false
            while (true) {
                currentCoroutineContext().ensureActive()
                val l = left.step(); val r = right.step()
                if (l != r) return false
                if (!l) break
                val count = dataColumns ?: left.getColumnCount()
                for (column in 0 until count) {
                    if (dataColumns != null) {
                        if ((!left.isNull(count + column) && left.getLong(count + column) > maxCellBytes) ||
                            (!right.isNull(count + column) && right.getLong(count + column) > maxCellBytes)) throw UnsupportedCell()
                    }
                    if (!sameCell(left, right, column, dataColumns?.let { it * 2 + column })) return false
                }
            }
            true
        } }
    }
    private fun sameCell(a: SQLiteStatement, b: SQLiteStatement, column: Int, rawText: Int?): Boolean {
        val type = a.getColumnType(column)
        if (type != b.getColumnType(column)) return false
        return when (type) {
            1 -> a.getLong(column) == b.getLong(column)
            2 -> a.getDouble(column).toBits() == b.getDouble(column).toBits()
            3 -> if (rawText == null) a.getText(column) == b.getText(column) else sameBytes(a,b,rawText)
            4 -> sameBytes(a,b,column)
            5 -> true
            else -> false
        }
    }
    private fun sameBytes(a: SQLiteStatement,b: SQLiteStatement,column: Int): Boolean {
        val left = a.getBlob(column)
        try {
            val right = b.getBlob(column)
            return try { left.contentEquals(right) } finally { right.fill(0) }
        } finally { left.fill(0) }
    }
    private class UnsupportedCell : Exception()
    private fun quoted(name: String) = "\"${name.replace("\"", "\"\"")}\""
}
