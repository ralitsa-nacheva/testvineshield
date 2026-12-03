package com.rncoding.testvineshield.core.data.repository

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.rncoding.testvineshield.core.data.local.database.VineshieldDatabase
import com.rncoding.testvineshield.core.data.local.database.entities.OccurrenceSymptomCrossRef
import com.rncoding.testvineshield.core.domain.auth.AuthenticatedUserSource
import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.repository.CatalogueSymptomRepository
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.LocalDate

class CatalogueSymptomRepositoryImpl(private val db: VineshieldDatabase,private val users: AuthenticatedUserSource) : CatalogueSymptomRepository {
    private class Rejected(val error: AppError) : IllegalStateException()
    private fun changed(): Nothing = throw Rejected(DiseaseError.InvalidInput("The symptom or occurrence changed. Reopen it; this symptom may already be recorded on that date.",reason = DiseaseValidationReason.SymptomChanged))
    private suspend fun write(ownerId: Long,vineyardId: Long,blockId: Long,parent: BlockDiseaseObservation,
        original: RecordedCatalogueSymptom?,symptomId: Long,date: LocalDate?,notes: String): Result<Unit,AppError> = try {
        val user = users.currentUserOrNull()
        if (user == null || user.userId != ownerId) throw Rejected(AuthError.NoActiveSession)
        db.useWriterConnection { connection -> connection.immediateTransaction {
            if (users.currentUserOrNull() !== user) throw Rejected(AuthError.NoActiveSession)
            val dao = db.diseaseOccurrenceDao()
            val current = dao.ownedCustomOccurrence(ownerId,vineyardId,blockId,parent.id) ?: changed()
            if (current.updatedAt != parent.updatedAt) changed()
            if (original != null) {
                if (original.occurrenceId != parent.id || original.symptomId != symptomId) changed()
                val old = dao.recordedSymptom(parent.id,symptomId,original.observedOn) ?: changed()
                if (old.notes != original.notes) changed()
            }
            if (date == null) {
                val old = original ?: changed()
                if (dao.removeRecordedSymptom(parent.id,symptomId,old.observedOn,old.notes) != 1) changed()
            } else {
                if (notes.length > 4000) throw Rejected(DiseaseError.InvalidInput("Use at most 4000 characters for notes.",reason = DiseaseValidationReason.Notes))
                if (current.curedAt?.let { date > it } == true)
                    throw Rejected(DiseaseError.InvalidInput("The symptom date cannot be after the resolution date.",reason = DiseaseValidationReason.SymptomAfterResolution))
                if (original == null && !dao.availableCustomSymptom(ownerId,current.diseaseId,symptomId)) changed()
                if ((original == null || original.observedOn != date) && dao.recordedSymptom(parent.id,symptomId,date) != null) changed()
                if (original == null) dao.insertObservedReferenceSymptom(OccurrenceSymptomCrossRef(parent.id,symptomId,date,"",notes))
                else if (dao.updateRecordedSymptom(parent.id,symptomId,original.observedOn,original.notes,date,notes) != 1) changed()
            }
            if (users.currentUserOrNull() !== user) throw Rejected(AuthError.NoActiveSession)
        } }
        Result.Success(Unit)
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (error: Rejected) { Result.Error(error.error) }
    catch (error: Exception) { Result.Error(UnexpectedError(error)) }
    override suspend fun save(ownerId: Long,vineyardId: Long,blockId: Long,parent: BlockDiseaseObservation,
        symptomId: Long,original: RecordedCatalogueSymptom?,date: LocalDate,notes: String) =
        write(ownerId,vineyardId,blockId,parent,original,symptomId,date,notes)
    override suspend fun remove(ownerId: Long,vineyardId: Long,blockId: Long,parent: BlockDiseaseObservation,
        original: RecordedCatalogueSymptom) = write(ownerId,vineyardId,blockId,parent,original,original.symptomId,null,"")
}
