package com.rncoding.testvineshield.core.presentation.backup

import androidx.lifecycle.ViewModelStore
import com.rncoding.testvineshield.core.data.backup.BackupArchiveCodecImpl
import com.rncoding.testvineshield.core.data.backup.BackupSnapshotRepositoryImpl
import com.rncoding.testvineshield.core.data.backup.crypto.AndroidBackupCipher
import com.rncoding.testvineshield.core.data.local.database.VineshieldDatabase
import com.rncoding.testvineshield.core.domain.auth.*
import com.rncoding.testvineshield.core.domain.backup.*
import com.rncoding.testvineshield.core.domain.datamodels.UserDomainModel
import com.rncoding.testvineshield.core.domain.security.SessionManager
import com.rncoding.testvineshield.di.commonModule
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.Test
import org.koin.core.parameter.parametersOf
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class BackupBindingTest {
    @Test fun productionCommonBindingsResolveTheCompleteBackupGraph() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val coordinator = mockk<AuthSessionCoordinator>()
        every { coordinator.authState } returns MutableStateFlow<AuthState>(AuthState.Authenticated(UserDomainModel(1, "fixture@example.invalid")))
        val store = ViewModelStore()
        val app = koinApplication {
            modules(commonModule, module {
                single<VineshieldDatabase> { mockk() } // No production DB/keys/accounts are opened.
                single<AuthSessionCoordinator> { coordinator }
                single<SessionManager> { mockk() }
                single<BackupCipher> { AndroidBackupCipher() }
            })
        }
        try {
            assertIs<BackupSnapshotRepositoryImpl>(app.koin.get<BackupSnapshotRepository>())
            assertIs<BackupArchiveCodecImpl>(app.koin.get<BackupArchiveCodec>())
            assertNotNull(app.koin.get<PrepareEncryptedBackupUseCase>())
            val vm = app.koin.get<BackupViewModel>(parameters = { parametersOf(1L) })
            store.put("backup", vm)
            runCurrent()
            assertEquals(BackupUiState(), vm.state.value)
        } finally {
            store.clear(); runCurrent(); app.close(); Dispatchers.resetMain()
        }
    }
}
