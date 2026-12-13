@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.rncoding.testvineshield.core.data.local.database

import androidx.room.Room
import com.rncoding.testvineshield.core.data.database_protection.*
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSUserDomainMask

internal fun createIosProtectedDatabaseProvider():VineshieldDatabaseProvider {
    val root=NSFileManager.defaultManager.URLForDirectory(NSDocumentDirectory,NSUserDomainMask,null,false,null)?.path
        ?: error("Unable to resolve database directory.")
    val builder={ path:String -> Room.databaseBuilder<VineshieldDatabase>(name=path) }
    val keys=createIosDatabaseKeyRepository()
    val access=IosNativeProtectionAccess(root,keys,roomProtectionAccess(builder),
        roomSourceSchemaProof { Room.inMemoryDatabaseBuilder<VineshieldDatabase>(factory=VineshieldConstructor::initialize) })
    return createProtectedVineshieldDatabaseProvider(scopedProtectedRoom(access,
        "$root/${DatabaseProtectionLayout.CANDIDATE}",builder))
}
