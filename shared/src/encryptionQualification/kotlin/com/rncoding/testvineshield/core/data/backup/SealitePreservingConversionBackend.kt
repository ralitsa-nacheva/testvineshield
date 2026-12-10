package com.rncoding.testvineshield.core.data.backup

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.pasichdev.sealite.Sealite
import io.github.pasichdev.sealite.SealiteDriver
import io.github.pasichdev.sealite.SealiteKey

/**
 * Opt-in qualification backend only. Synthetic bounded fixtures, not a production migration API.
 * Caller must exclude writers. No activation, deletion, key persistence or logical Room migration.
 */
internal class SealitePreservingConversionBackend {
    fun copyAndVerify(source: String, candidate: String, key: SealiteKey) {
        require(source != candidate)
        check(Sealite.check(source, key) == Sealite.CheckResult.NotEncrypted)
        // SQLITE_OPEN_READONLY=1: never create or recover/write a missing/damaged source.
        val before = BundledSQLiteDriver().open(source, 1).use { snapshot(it) }
        Sealite.encryptPlaintext(source, candidate, key) // Provider refuses existing candidate/sidecars.
        val copied = SealiteDriver(key).use { driver -> driver.open(candidate, 1).use { connection ->
            check(query(connection, "PRAGMA cipher_version").isNotBlank())
            check(query(connection, "PRAGMA cipher_status") == "1")
            connection.prepare("PRAGMA cipher_integrity_check").use { check(!it.step()) }
            snapshot(connection)
        } }
        check(before == copied) { "Qualification copy verification failed; preserve both files." }
        val after = BundledSQLiteDriver().open(source, 1).use { snapshot(it) }
        check(before == after) { "Qualification source changed; preserve both files." }
    }
    private fun query(c: SQLiteConnection, sql: String) = c.prepare(sql).use { check(it.step()); it.getText(0) }
    private fun snapshot(c: SQLiteConnection): Map<String, List<List<String>>> {
        check(query(c, "PRAGMA integrity_check") == "ok")
        c.prepare("PRAGMA foreign_key_check").use { check(!it.step()) }
        var rows = 0; var cells = 0; var textUnits = 0L
        fun read(sql: String): List<List<String>> = c.prepare(sql).use { s ->
            val result = mutableListOf<List<String>>()
            while (s.step()) {
                check(++rows <= 10_000) { "Qualification fixture row limit exceeded." }
                result.add(List(s.getColumnCount()) { col ->
                    check(++cells <= 100_000)
                    val value = when (s.getColumnType(col)) {
                        1 -> "i:${s.getLong(col)}"
                        2 -> "r:${s.getDouble(col)}"
                        3 -> "t:${s.getText(col)}"
                        4 -> "b:${s.getBlob(col).joinToString(",")}" // Fixture data only; never logged.
                        5 -> "null"
                        else -> error("Unknown SQLite type")
                    }
                    textUnits += value.length; check(textUnits <= 8_000_000L); value
                })
            }
            result.sortedWith(Comparator { a, b ->
                var compared = 0
                for (i in 0 until minOf(a.size, b.size)) { compared = a[i].compareTo(b[i]); if (compared != 0) break }
                if (compared != 0) compared else a.size.compareTo(b.size)
            })
        }
        val names = c.prepare("SELECT name FROM sqlite_schema WHERE type='table' ORDER BY name").use { s -> buildList { while (s.step()) add(s.getText(0)) } }
        check(names.size <= 100 && names.none { it in setOf("__schema__", "__meta__") })
        return names.associateWith { name -> read("SELECT * FROM \"${name.replace("\"", "\"\"")}\"") } + mapOf(
            "__schema__" to read("SELECT type,name,tbl_name,sql FROM sqlite_schema ORDER BY type,name"),
            "__meta__" to listOf(listOf(query(c, "PRAGMA user_version"), query(c, "PRAGMA application_id"), query(c, "PRAGMA auto_vacuum")))
        )
    }
}
