package com.rncoding.testvineshield.core.domain.usecases.disease

import com.rncoding.testvineshield.core.domain.auth.AuthenticatedUserProvider
import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.repository.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.LocalDate

class RecordCatalogueSymptomUseCase(private val users: AuthenticatedUserProvider,private val vineyards: VineyardRepository,
    private val symptoms: CatalogueSymptomRepository,private val clock: AppClock) {
    suspend operator fun invoke(ownerId: Long,vineyardId: Long,blockId: Long,parent: BlockDiseaseObservation,
        symptomId: Long,original: RecordedCatalogueSymptom?,date: LocalDate,notes: String): Result<Unit,AppError> {
        if (users.currentUserOrNull()?.userId != ownerId) return Result.Error(AuthError.NoActiveSession)
        if (parent.isPredefined || symptomId <= 0) return Result.Error(DiseaseError.InvalidInput("This symptom is unavailable for the observation.",reason = DiseaseValidationReason.SymptomUnavailable))
        if (notes.trim().length > 4000) return Result.Error(DiseaseError.InvalidInput("Use at most 4000 characters for notes.",reason = DiseaseValidationReason.Notes))
        return try {
            validateObservationDate(vineyards,ownerId,vineyardId,date,clock.nowMillis())?.let { return Result.Error(it) }
            symptoms.save(ownerId,vineyardId,blockId,parent,symptomId,original,date,notes.trim())
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { Result.Error(UnexpectedError(error)) }
    }
    suspend fun remove(ownerId: Long,vineyardId: Long,blockId: Long,parent: BlockDiseaseObservation,
        original: RecordedCatalogueSymptom): Result<Unit,AppError> {
        if (users.currentUserOrNull()?.userId != ownerId) return Result.Error(AuthError.NoActiveSession)
        return symptoms.remove(ownerId,vineyardId,blockId,parent,original)
    }
}
