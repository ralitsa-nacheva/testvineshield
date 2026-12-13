package com.rncoding.testvineshield.core.data.local.database

import android.content.Context
import androidx.room.Room
import com.rncoding.testvineshield.core.data.database_protection.*
import java.io.File

internal fun createAndroidProtectedDatabaseProvider(context:Context):VineshieldDatabaseProvider {
    val app=context.applicationContext
    val root=File(app.dataDir,"databases")
    val builder={ path:String -> Room.databaseBuilder<VineshieldDatabase>(app,path) }
    val keys=createAndroidDatabaseKeyRepository(app)
    val access=AndroidNativeProtectionAccess(root,keys,roomProtectionAccess(builder),
        roomSourceSchemaProof { Room.inMemoryDatabaseBuilder<VineshieldDatabase>(app) })
    return createProtectedVineshieldDatabaseProvider(scopedProtectedRoom(access,
        File(root,DatabaseProtectionLayout.CANDIDATE).absolutePath,builder))
}
