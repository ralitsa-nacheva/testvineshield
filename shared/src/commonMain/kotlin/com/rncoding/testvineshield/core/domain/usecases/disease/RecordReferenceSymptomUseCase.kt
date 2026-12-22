package com.rncoding.testvineshield.core.domain.usecases.disease

import com.rncoding.testvineshield.core.domain.auth.AuthenticatedUserProvider
import com.rncoding.testvineshield.core.domain.datamodels.BlockDiseaseObservation
import com.rncoding.testvineshield.core.domain.datamodels.ObservedReferenceSymptom
import com.rncoding.testvineshield.core.domain.datamodels.ReferenceSymptom
import com.rncoding.testvineshield.core.domain.error.AppError
import com.rncoding.testvineshield.core.domain.error.AuthError
import com.rncoding.testvineshield.core.domain.error.DiseaseValidationReason
import com.rncoding.testvineshield.core.domain.error.DiseaseError
import com.rncoding.testvineshield.core.domain.error.Result
import com.rncoding.testvineshield.core.domain.error.UnexpectedError
import com.rncoding.testvineshield.core.domain.repository.DiseaseRepository
import com.rncoding.testvineshield.core.domain.repository.VineyardRepository
import com.rncoding.testvineshield.core.domain.time.AppClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.LocalDate

class RecordReferenceSymptomUseCase(
    private val users: AuthenticatedUserProvider,
    private val vineyards: VineyardRepository,
    private val diseases: DiseaseRepository,
    private val clock: AppClock
) {
    suspend operator fun invoke(
        ownerId: Long, vineyardId: Long, blockId: Long, observation: BlockDiseaseObservation,
        symptom: ReferenceSymptom, existing: ObservedReferenceSymptom?, observedOn: LocalDate, notes: String
    ): Result<Unit, AppError> {
        if (users.currentUserOrNull()?.userId != ownerId) return Result.Error(AuthError.NoActiveSession)
        if (symptom.diseaseCode != observation.diseaseCode ||
            (existing != null && (existing.kind != symptom || existing !in observation.referenceSymptoms))
        ) return Result.Error(DiseaseError.InvalidInput("This symptom is unavailable for the observation.", reason = DiseaseValidationReason.SymptomUnavailable))
        val resolutionDate = observation.curedAt
        if (resolutionDate != null && observedOn > resolutionDate) {
            return Result.Error(DiseaseError.InvalidInput("The symptom date cannot be after the resolution date.", reason = DiseaseValidationReason.SymptomAfterResolution))
        }
        val normalizedNotes = notes.trim()
        if (normalizedNotes.length > 4000) {
            return Result.Error(DiseaseError.InvalidInput("Use at most 4000 characters for notes.", reason = DiseaseValidationReason.Notes))
        }

        return try {
            validateObservationDate(vineyards, ownerId, vineyardId, observedOn, clock.nowMillis())
                ?.let { return Result.Error(it) }
            currentCoroutineContext().ensureActive()
            if (users.currentUserOrNull()?.userId != ownerId) return Result.Error(AuthError.NoActiveSession)
            val recorded = if (existing == null) {
                diseases.recordOwnedReferenceSymptom(
                    ownerId, vineyardId, blockId, observation.id, observation.updatedAt, observedOn, normalizedNotes, symptom
                )
            } else {
                diseases.updateOwnedReferenceSymptom(
                    ownerId, vineyardId, blockId, observation.id, observation.updatedAt,
                    existing.symptomId, existing.observedOn, existing.notes, observedOn, normalizedNotes
                )
            }
            val recordedValue=when(recorded) {
                is Result.Error ->return recorded
                is Result.Success ->recorded.data
            }
            if (users.currentUserOrNull()?.userId != ownerId) Result.Error(AuthError.NoActiveSession)
            else if (recordedValue) Result.Success(Unit)
            else Result.Error(DiseaseError.InvalidInput("The observation or symptom changed. Close and reopen it.", reason = DiseaseValidationReason.SymptomChanged))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.Error(UnexpectedError(error))
        }
    }

    suspend fun remove(
        ownerId: Long, vineyardId: Long, blockId: Long, observation: BlockDiseaseObservation,
        existing: ObservedReferenceSymptom
    ): Result<Unit, AppError> {
        if (users.currentUserOrNull()?.userId != ownerId) return Result.Error(AuthError.NoActiveSession)
        if (existing !in observation.referenceSymptoms) {
            return Result.Error(DiseaseError.InvalidInput("This observation has no matching recorded symptom.", reason = DiseaseValidationReason.SymptomMissing))
        }
        return try {
            currentCoroutineContext().ensureActive()
            val removed = diseases.removeOwnedReferenceSymptom(
                ownerId, vineyardId, blockId, observation.id, observation.updatedAt,
                existing.symptomId, existing.observedOn, existing.notes
            )
            val removedValue=when(removed) {
                is Result.Error ->return removed
                is Result.Success ->removed.data
            }
            if (users.currentUserOrNull()?.userId != ownerId) Result.Error(AuthError.NoActiveSession)
            else if (removedValue) Result.Success(Unit)
            else Result.Error(DiseaseError.InvalidInput("The observation or symptom changed. Close and reopen it.", reason = DiseaseValidationReason.SymptomChanged))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.Error(UnexpectedError(error))
        }
    }
}
