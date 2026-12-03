package com.rncoding.testvineshield.core.presentation.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.PolymorphicSerializer
import kotlinx.serialization.json.Json
import kotlin.test.*

class BackupRouteSerializationTest {
    @Test fun registryRestoresOnlyRouteWithoutSecretDrafts() {
        val json = Json { serializersModule = vineShieldSerializersModule }
        val serializer = PolymorphicSerializer(NavKey::class)
        val encoded = json.encodeToString(serializer, BackupRoute)
        assertEquals(BackupRoute, json.decodeFromString(serializer, encoded))
        assertFalse(encoded.contains("passphrase", ignoreCase = true))
        assertFalse(encoded.contains("content", ignoreCase = true))
    }
    @Test fun restoreRouteSavesNoPreviewBytesOrCredentials() {
        val json=Json {serializersModule=vineShieldSerializersModule}
        val serializer=PolymorphicSerializer(NavKey::class)
        val encoded=json.encodeToString(serializer,RestoreRoute)
        assertEquals(RestoreRoute,json.decodeFromString(serializer,encoded))
        for(secret in listOf("passphrase","preview","ticket","bytes","uri","ownerId")) assertFalse(encoded.contains(secret,ignoreCase=true))
    }
}
