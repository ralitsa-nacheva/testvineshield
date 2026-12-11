package com.rncoding.testvineshield.core.data.database_protection

/** No arbitrary names, delete, overwrite or plaintext temporary-file API. */
internal enum class ProtectionDatabaseFile(val fileName: String) {
    Source(DatabaseProtectionLayout.SOURCE), Candidate(DatabaseProtectionLayout.CANDIDATE),
    Reference(DatabaseProtectionLayout.REFERENCES[0]), RetryReference(DatabaseProtectionLayout.REFERENCES[1])
}
internal interface ProtectionBackendStorage {
    val probe: DatabaseProtectionFileProbe
    fun path(file: ProtectionDatabaseFile): String
    /** Exclusive empty-file reservation for a NEW protected Room database only. */
    fun reserveEmpty(file: ProtectionDatabaseFile)
}
internal fun ProtectionBackendStorage.hasFootprint(file: ProtectionDatabaseFile): Boolean {
    check(!probe.list().unavailable) { "Protection storage unavailable." }
    val names = listOf(file.fileName) + DatabaseProtectionLayout.suffixes.map { file.fileName + it } +
        (if (file == ProtectionDatabaseFile.Source) emptyList() else listOf(".${file.fileName}.sealite.lock"))
    return names.map { name ->
        val result = probe.read(name,0)
        check(result.kind != ProbeKind.Unavailable) { "Protection storage unavailable." }
        result.kind != ProbeKind.Missing
    }.any { it }
}
