package com.rncoding.testvineshield.core.data.repository

import com.rncoding.testvineshield.core.domain.datamodels.SessionDomainModel
import com.rncoding.testvineshield.core.domain.error.Result
import com.rncoding.testvineshield.core.domain.error.StorageError
import com.rncoding.testvineshield.core.domain.security.SecureStorage
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame

class SessionStorageFailureTest {
    private val storage = mockk<SecureStorage>()
    private val repository = SessionRepositoryImpl(storage, Json)
    private val session = SessionDomainModel(1, 100, 100, 200)

    @Test fun unreadableSessionIsTypedAndNotAutomaticallyDeleted() = runTest {
        val cause = IllegalStateException("Key unavailable")
        coEvery { storage.get(any()) } throws cause
        val error = assertIs<StorageError.ReadError>(assertIs<Result.Error<*>>(repository.getSession()).error)
        assertSame(cause, error.cause)
        coVerify(exactly = 0) { storage.delete(any()) }
        coVerify(exactly = 0) { storage.clear() }
        coVerify(exactly = 0) { storage.save(any(), any()) }
    }

    @Test fun unconfirmedWriteDoesNotReportSuccess() = runTest {
        val cause = IllegalStateException("Write unconfirmed")
        coEvery { storage.save(any(), any()) } throws cause
        val error = assertIs<StorageError.WriteError>(assertIs<Result.Error<*>>(repository.saveSession(session)).error)
        assertSame(cause, error.cause)
    }

    @Test fun unconfirmedDeleteDoesNotReportLoggedOutSuccess() = runTest {
        val cause = IllegalStateException("Delete unconfirmed")
        coEvery { storage.delete(any()) } throws cause
        val error = assertIs<StorageError.DeleteError>(assertIs<Result.Error<*>>(repository.clearSession()).error)
        assertSame(cause, error.cause)
    }

    @Test fun cancellationPropagatesForEachStorageOperation() = runTest {
        coEvery { storage.get(any()) } throws CancellationException("read")
        coEvery { storage.save(any(), any()) } throws CancellationException("save")
        coEvery { storage.delete(any()) } throws CancellationException("delete")
        assertFailsWith<CancellationException> { repository.getSession() }
        assertFailsWith<CancellationException> { repository.saveSession(session) }
        assertFailsWith<CancellationException> { repository.clearSession() }
    }

    @Test fun malformedJsonIsCorruptionNotAnAbsentSession() = runTest {
        coEvery { storage.get(any()) } returns "{broken"
        assertIs<StorageError.CorruptedData>(assertIs<Result.Error<*>>(repository.getSession()).error)
        coVerify(exactly = 0) { storage.delete(any()) }
    }

    @Test fun genuinelyMissingSessionRemainsNormalLogout() = runTest {
        coEvery { storage.get(any()) } returns null
        assertEquals(Result.Success(null), repository.getSession())
    }
}
