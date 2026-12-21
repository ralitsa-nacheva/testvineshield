package com.rncoding.testvineshield.core.data.repository

import com.rncoding.testvineshield.core.data.disease_risk.alerts.*
import com.rncoding.testvineshield.core.data.local.database.daos.BlockDao
import com.rncoding.testvineshield.core.data.local.mappers.BlockMapper
import com.rncoding.testvineshield.core.domain.datamodels.BlockDomainModel
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.error.Result
import io.mockk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class BlockRepositoryBoundaryTest {
    private val dao = mockk<BlockDao>()
    private val writes = mockk<BlockContextWrites>()
    private val repository = BlockRepositoryImpl(dao, BlockMapper(), writes)
    private val block = BlockDomainModel(3, 2, "Block", null, "Merlot", "red", "SO4", null, null, null, null)

    @Test fun updateUsesGuardedBoundary(): Unit = runBlocking {
        coEvery { writes.update(block) } returns 1
        assertEquals(Result.Success(Unit), repository.updateBlock(block))
        coVerify(exactly = 1) { writes.update(block) }
        confirmVerified(dao)
    }
    @Test fun absentOrForeignBlockIsNotFound(): Unit = runBlocking {
        coEvery { writes.update(block) } returns 0
        assertEquals(Result.Error(BlockError.NotFound), repository.updateBlock(block))
    }
    @Test fun lostAuthorityIsTyped(): Unit = runBlocking {
        coEvery { writes.update(block) } throws BlockContextAuthorityUnavailable()
        assertEquals(Result.Error(AuthError.NoActiveSession), repository.updateBlock(block))
    }
    @Test fun genuineFailureKeepsUpdateCause(): Unit = runBlocking {
        val cause = IllegalStateException("database fault")
        coEvery { writes.update(block) } throws cause
        val error = assertIs<DatabaseError.Unknown>(assertIs<Result.Error<*>>(repository.updateBlock(block)).error)
        assertEquals(DatabaseError.Operation.UPDATE, error.operation)
        assertSame(cause, error.cause)
    }
    @Test fun cancellationPropagates(): Unit = runBlocking {
        coEvery { writes.update(block) } throws CancellationException("cancelled")
        assertFailsWith<CancellationException> { repository.updateBlock(block) }
    }
}
