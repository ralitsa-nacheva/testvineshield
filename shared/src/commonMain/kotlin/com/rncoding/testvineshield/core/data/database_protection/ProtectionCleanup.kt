package com.rncoding.testvineshield.core.data.database_protection

/** Fixed obsolete paths only. Main files follow their sidecars; each removal must be durable. */
internal object ProtectionCleanupLayout {
    val names=DatabaseProtectionLayout.REFERENCES.flatMapIndexed { index,base ->
        DatabaseProtectionLayout.suffixes.map { base+it } + base + DatabaseProtectionLayout.REFERENCE_LOCKS[index]
    } + DatabaseProtectionLayout.suffixes.map { DatabaseProtectionLayout.SOURCE+it } + DatabaseProtectionLayout.SOURCE
}
internal interface ProtectionCleanupFiles {
    /** Sync protected main/sidecars and directory metadata before obsolete copies are removed. */
    fun confirmProtectedDurable()
    /** Missing is idempotent. Reject nonregular paths; sync removal before returning. */
    fun removeObsolete(name:String)
}
internal fun obsoleteFilesAbsent(probe:DatabaseProtectionFileProbe):Boolean =
    ProtectionCleanupLayout.names.all { probe.read(it,0).kind==ProbeKind.Missing }
