package com.rncoding.testvineshield.core.data.repository

import com.rncoding.testvineshield.core.data.disease_risk.alerts.*
import com.rncoding.testvineshield.core.data.local.database.VineshieldDatabase
import com.rncoding.testvineshield.core.data.local.database.daos.DiseaseOccurrenceDao
import com.rncoding.testvineshield.core.domain.auth.AuthenticatedUserSource
import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.error.Result
import io.mockk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlin.test.*

class SymptomRepositoryBoundaryTest {
    private val dao=mockk<DiseaseOccurrenceDao>()
    private val writes=mockk<SymptomContextWrites>()
    private val repository=DiseaseRepositoryImpl(mockk(),dao,mockk(),mockk(),mockk(),mockk(),mockk(),mockk(),mockk(),mockk(),mockk(),writes)
    private val db=mockk<VineshieldDatabase>()
    private val user=UserDomainModel(1,"owner@example.invalid")
    private val users=mockk<AuthenticatedUserSource>()
    private val catalogue=CatalogueSymptomRepositoryImpl(db,users,writes)
    private val date=LocalDate(2026,12,1)
    private val parent=BlockDiseaseObservation(7,"Custom",date,50,DiseaseOccurrenceStatus.ACTIVE,null,null,100,null,diseaseId=4,isPredefined=false)
    private val original=RecordedCatalogueSymptom(7,8,"Sign",date,"old")
    private val scope=SymptomEditScope(1,2,3,7,100)
    init {every {users.currentUserOrNull()} returns user;every {db.diseaseOccurrenceDao()} returns dao}
    private fun executeCallback() {coEvery {writes.write(any(),any())} coAnswers {secondArg<suspend()->Boolean>().invoke()}}
    private suspend fun reference(action:Int):Result<Boolean,AppError> = when(action) {
        0 ->repository.recordOwnedReferenceSymptom(1,2,3,7,100,date,"new",ReferenceSymptom.LEAF_OIL_SPOT)
        1 ->repository.updateOwnedReferenceSymptom(1,2,3,7,100,8,date,"old",date,"new")
        else ->repository.removeOwnedReferenceSymptom(1,2,3,7,100,8,date,"old")
    }
    @Test fun allReferenceWritesUseGuardAndExistingScopedDao():Unit=runBlocking {
        executeCallback()
        coEvery {dao.recordOwnedReferenceSymptom(1,2,3,7,100,date,"new",ReferenceSymptom.LEAF_OIL_SPOT)} returns true
        coEvery {dao.updateOwnedReferenceSymptom(1,2,3,7,100,8,date,"old",date,"new")} returns 1
        coEvery {dao.removeOwnedReferenceSymptom(1,2,3,7,100,8,date,"old")} returns 1
        for(action in 0..2)assertEquals(Result.Success(true),reference(action))
        coVerify(exactly=3){writes.write(scope,any())}
        coVerify(exactly=1){dao.recordOwnedReferenceSymptom(1,2,3,7,100,date,"new",ReferenceSymptom.LEAF_OIL_SPOT)}
        coVerify(exactly=1){dao.updateOwnedReferenceSymptom(1,2,3,7,100,8,date,"old",date,"new")}
        coVerify(exactly=1){dao.removeOwnedReferenceSymptom(1,2,3,7,100,8,date,"old")}
        confirmVerified(dao)
    }
    @Test fun rejectedGuardNeverFallsBackToReferenceDao():Unit=runBlocking {
        coEvery {writes.write(any(),any())} returns false
        for(action in 0..2)assertEquals(Result.Success(false),reference(action));confirmVerified(dao)
    }
    @Test fun referenceAuthorityFailureIsTyped():Unit=runBlocking {
        coEvery {writes.write(any(),any())} throws OccurrenceContextAuthorityUnavailable()
        for(action in 0..2)assertEquals(Result.Error(AuthError.NoActiveSession),reference(action));confirmVerified(dao)
    }
    @Test fun referenceCancellationPropagates():Unit=runBlocking {
        coEvery {writes.write(any(),any())} throws CancellationException("cancelled")
        for(action in 0..2)assertFailsWith<CancellationException>{reference(action)};confirmVerified(dao)
    }
    @Test fun referenceFailureKeepsCause():Unit=runBlocking {
        val cause=IllegalStateException("controlled");coEvery {writes.write(any(),any())} throws cause
        for(action in 0..2)assertSame(cause,assertIs<UnexpectedError>(assertIs<Result.Error<*>>(reference(action)).error).cause)
    }
    @Test fun catalogueUsesGuardBeforeDao():Unit=runBlocking {
        coEvery {writes.write(any(),any())} returns true
        assertEquals(Result.Success(Unit),catalogue.save(1,2,3,parent,8,null,date,"new"))
        assertEquals(Result.Success(Unit),catalogue.remove(1,2,3,parent,original))
        coVerify(exactly=2){writes.write(scope,any())};confirmVerified(dao)
    }
    @Test fun catalogueUnavailableGuardKeepsConflictReason():Unit=runBlocking {
        coEvery {writes.write(any(),any())} returns false
        for(value in listOf(catalogue.save(1,2,3,parent,8,null,date,"new"),catalogue.remove(1,2,3,parent,original)))
            assertEquals(DiseaseValidationReason.SymptomChanged,assertIs<DiseaseError.InvalidInput>(assertIs<Result.Error<*>>(value).error).reason)
        confirmVerified(dao)
    }
    @Test fun catalogueAuthorityFailureIsTyped():Unit=runBlocking {
        coEvery {writes.write(any(),any())} throws OccurrenceContextAuthorityUnavailable()
        assertEquals(Result.Error(AuthError.NoActiveSession),catalogue.save(1,2,3,parent,8,null,date,"new"));confirmVerified(dao)
    }
    @Test fun catalogueCancellationPropagates():Unit=runBlocking {
        coEvery {writes.write(any(),any())} throws CancellationException("cancelled")
        assertFailsWith<CancellationException>{catalogue.remove(1,2,3,parent,original)};confirmVerified(dao)
    }
    @Test fun catalogueWrongVisibleOwnerNeverEntersGuard():Unit=runBlocking {
        every {users.currentUserOrNull()} returns null
        assertEquals(Result.Error(AuthError.NoActiveSession),catalogue.save(1,2,3,parent,8,null,date,"new"));confirmVerified(writes,dao)
    }
}
