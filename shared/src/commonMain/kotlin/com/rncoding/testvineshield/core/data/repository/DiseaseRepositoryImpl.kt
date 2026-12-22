package com.rncoding.testvineshield.core.data.repository

import com.rncoding.testvineshield.core.data.local.database.daos.DiseaseAlertDao
import com.rncoding.testvineshield.core.data.local.database.daos.DiseaseDao
import com.rncoding.testvineshield.core.data.local.database.daos.DiseaseOccurrenceDao
import com.rncoding.testvineshield.core.data.local.database.daos.SymptomDao
import com.rncoding.testvineshield.core.data.local.mappers.DiseaseAlertMapper
import com.rncoding.testvineshield.core.data.local.mappers.DiseaseMapper
import com.rncoding.testvineshield.core.data.local.mappers.DiseaseOccurrenceMapper
import com.rncoding.testvineshield.core.data.local.mappers.SymptomMapper
import com.rncoding.testvineshield.core.domain.datamodels.DiseaseAlertDomainModel
import com.rncoding.testvineshield.core.domain.datamodels.DiseaseDomainModel
import com.rncoding.testvineshield.core.domain.datamodels.DiseaseOccurrenceDomainModel
import com.rncoding.testvineshield.core.domain.datamodels.SymptomDomainModel
import com.rncoding.testvineshield.core.domain.repository.DiseaseRepository
import com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus
import kotlinx.datetime.LocalDate
import com.rncoding.testvineshield.core.domain.datamodels.ObservedReferenceSymptom
import com.rncoding.testvineshield.core.domain.datamodels.CompletedBlockActivity
import com.rncoding.testvineshield.core.domain.datamodels.LinkedObservationActivity
import com.rncoding.testvineshield.core.domain.datamodels.ReferenceSymptom
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.Flow
import com.rncoding.testvineshield.core.domain.datamodels.BlockDiseaseObservation
import kotlinx.coroutines.flow.map

import androidx.room.RoomDatabase
import com.rncoding.testvineshield.core.data.disease_risk.alerts.*
import com.rncoding.testvineshield.core.domain.security.SessionManager
import com.rncoding.testvineshield.core.domain.time.AppClock
import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskEvaluationCoordinator
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.error.Result
import kotlinx.coroutines.CancellationException

class DiseaseRepositoryImpl internal constructor(
    private val diseaseDao: DiseaseDao,
    private val diseaseOccurrenceDao: DiseaseOccurrenceDao,
    private val symptomDao: SymptomDao,
    private val diseaseAlertDao: DiseaseAlertDao,
    private val diseaseMapper: DiseaseMapper,
    private val diseaseOccurrenceMapper: DiseaseOccurrenceMapper,
    private val symptomMapper: SymptomMapper,
    private val diseaseAlertMapper: DiseaseAlertMapper,
    private val workspaceCatalogue: com.rncoding.testvineshield.core.domain.repository.WorkspaceCatalogueRepository,
    private val occurrenceEdits: OccurrenceContextWrites,
    private val occurrenceCreates: OccurrenceCreationWrites,
    private val symptomWrites: SymptomContextWrites
) : DiseaseRepository {
    constructor(
        diseaseDao: DiseaseDao, diseaseOccurrenceDao: DiseaseOccurrenceDao, symptomDao: SymptomDao,
        diseaseAlertDao: DiseaseAlertDao, diseaseMapper: DiseaseMapper,
        diseaseOccurrenceMapper: DiseaseOccurrenceMapper, symptomMapper: SymptomMapper,
        diseaseAlertMapper: DiseaseAlertMapper,
        workspaceCatalogue: com.rncoding.testvineshield.core.domain.repository.WorkspaceCatalogueRepository,
        database: RoomDatabase, sessions: SessionManager, clock: AppClock,
        evaluationCoordinator: DiseaseRiskEvaluationCoordinator = DiseaseRiskEvaluationCoordinator()
    ) : this(diseaseDao,diseaseOccurrenceDao,symptomDao,diseaseAlertDao,diseaseMapper,
        diseaseOccurrenceMapper,symptomMapper,diseaseAlertMapper,workspaceCatalogue,
        RiskOccurrenceContextWriter(RoomRiskSnapshotTransactions(database),sessions,clock,evaluationCoordinator) { _, edit ->
            val scope=edit.scope
            when(edit) {
                is OccurrenceContextEdit.Status -> diseaseOccurrenceDao.updateOwnedBlockOccurrenceStatus(
                    scope.ownerId,scope.vineyardId,scope.blockId,scope.occurrenceId,scope.expectedUpdatedAt,
                    edit.status,edit.curedAt,scope.updatedAt)
                is OccurrenceContextEdit.Details -> diseaseOccurrenceDao.updateOwnedBlockOccurrenceDetails(
                    scope.ownerId,scope.vineyardId,scope.blockId,scope.occurrenceId,scope.expectedUpdatedAt,
                    edit.observedOn,edit.severity,edit.notes,scope.updatedAt)
            }
        },RiskOccurrenceCreationWriter(RoomRiskSnapshotTransactions(database),sessions,clock,evaluationCoordinator) { _, owner, occurrence ->
            diseaseOccurrenceDao.insertOwnedBlockOccurrence(owner,diseaseOccurrenceMapper.toEntity(occurrence))
        },RiskSymptomContextWriter(RoomRiskSnapshotTransactions(database),sessions,clock,evaluationCoordinator))

    private suspend fun editOccurrence(edit: OccurrenceContextEdit): Result<Boolean,AppError> = try {
        Result.Success(occurrenceEdits.update(edit)==1)
    } catch (error: CancellationException) {
        throw error
    } catch (error: OccurrenceContextAuthorityUnavailable) {
        Result.Error(AuthError.NoActiveSession)
    } catch (error: Exception) {
        Result.Error(DatabaseError.Unknown(DatabaseError.Operation.UPDATE,error))
    }

    override fun observeOwnedBlockOccurrences(
        ownerId: Long, vineyardId: Long, blockId: Long
    ): Flow<List<BlockDiseaseObservation>> =
        combine(
            diseaseOccurrenceDao.observeOwnedBlockOccurrences(ownerId, vineyardId, blockId),
            diseaseOccurrenceDao.observeOwnedObservationSymptoms(ownerId, vineyardId, blockId),
            diseaseOccurrenceDao.observeOwnedCatalogueSymptoms(ownerId,vineyardId,blockId)
        ) { rows, symptoms, catalogueSymptoms ->
            val byOccurrence = symptoms.groupBy { it.occurrenceId }
            rows.map { row ->
                val choices = (if (row.isPredefined) ReferenceSymptom.forDisease(row.diseaseCode) else emptyList()).associateBy { it.code }
                val recorded = byOccurrence[row.id].orEmpty().mapNotNull { symptom ->
                    choices[symptom.code]?.let { kind ->
                        ObservedReferenceSymptom(symptom.symptomId, kind, symptom.observedOn, symptom.notes)
                    }
                }
                BlockDiseaseObservation(
                    row.id, row.diseaseName, row.observedOn, row.severity, row.status, row.notes, row.curedAt,
                    row.updatedAt, row.diseaseCode, recorded, row.diseaseId,row.isPredefined,
                    catalogueSymptoms.filter { it.occurrenceId == row.id }
                )
            }
        }

    override suspend fun createOwnedBlockOccurrence(ownerId: Long, occurrence: DiseaseOccurrenceDomainModel): Result<Long?,AppError> = try {
        Result.Success(occurrenceCreates.create(ownerId,occurrence))
    } catch (error: CancellationException) {
        throw error
    } catch (error: OccurrenceContextAuthorityUnavailable) {
        Result.Error(AuthError.NoActiveSession)
    } catch (error: Exception) {
        Result.Error(DatabaseError.Unknown(DatabaseError.Operation.INSERT,error))
    }

    override suspend fun updateOwnedBlockOccurrenceStatus(
        ownerId: Long,
        vineyardId: Long,
        blockId: Long,
        occurrenceId: Long,
        expectedUpdatedAt: Long,
        status: DiseaseOccurrenceStatus,
        curedAt: LocalDate?,
        updatedAt: Long
    ): Result<Boolean,AppError> = editOccurrence(OccurrenceContextEdit.Status(
        OccurrenceEditScope(ownerId,vineyardId,blockId,occurrenceId,expectedUpdatedAt,updatedAt),status,curedAt))

    override suspend fun updateOwnedBlockOccurrenceDetails(
        ownerId: Long,
        vineyardId: Long,
        blockId: Long,
        occurrenceId: Long,
        expectedUpdatedAt: Long,
        observedOn: LocalDate,
        severity: Int,
        notes: String?,
        updatedAt: Long
    ): Result<Boolean,AppError> = editOccurrence(OccurrenceContextEdit.Details(
        OccurrenceEditScope(ownerId,vineyardId,blockId,occurrenceId,expectedUpdatedAt,updatedAt),observedOn,severity,notes))

    private suspend fun writeSymptom(scope:SymptomEditScope,mutation:suspend()->Boolean):Result<Boolean,AppError> = try {
        Result.Success(symptomWrites.write(scope,mutation))
    } catch (error:CancellationException) {throw error}
    catch (error:OccurrenceContextAuthorityUnavailable) {Result.Error(AuthError.NoActiveSession)}
    catch (error:Exception) {Result.Error(UnexpectedError(error))}

    override suspend fun recordOwnedReferenceSymptom(
        ownerId: Long, vineyardId: Long, blockId: Long, occurrenceId: Long,
        expectedUpdatedAt: Long, observedOn: LocalDate, notes: String, symptom: ReferenceSymptom
    ): Result<Boolean,AppError> = writeSymptom(SymptomEditScope(ownerId,vineyardId,blockId,occurrenceId,expectedUpdatedAt)) {
        diseaseOccurrenceDao.recordOwnedReferenceSymptom(
        ownerId, vineyardId, blockId, occurrenceId, expectedUpdatedAt, observedOn, notes, symptom
        )
    }

    override fun observeCompletedActivitiesForLink(
        ownerId: Long, vineyardId: Long, blockId: Long
    ): Flow<List<CompletedBlockActivity>> =
        diseaseOccurrenceDao.observeCompletedActivitiesForLink(ownerId, vineyardId, blockId)

    override fun observeOwnedOccurrenceActivityLinks(
        ownerId: Long, vineyardId: Long, blockId: Long
    ): Flow<List<LinkedObservationActivity>> =
        diseaseOccurrenceDao.observeOwnedOccurrenceActivityLinks(ownerId, vineyardId, blockId)

    override suspend fun linkOwnedCompletedActivity(
        ownerId: Long, vineyardId: Long, blockId: Long, occurrenceId: Long,
        expectedUpdatedAt: Long, activityId: Long, completedOn: LocalDate, linkedOn: LocalDate
    ): Boolean = diseaseOccurrenceDao.linkOwnedCompletedActivity(
        ownerId, vineyardId, blockId, occurrenceId, expectedUpdatedAt, activityId, completedOn, linkedOn
    )

    override suspend fun unlinkOwnedOccurrenceActivity(
        ownerId: Long, vineyardId: Long, blockId: Long, occurrenceId: Long, activityId: Long
    ): Boolean = diseaseOccurrenceDao.unlinkOwnedOccurrenceActivity(ownerId, vineyardId, blockId, occurrenceId, activityId) == 1

    override suspend fun updateOwnedReferenceSymptom(
        ownerId: Long, vineyardId: Long, blockId: Long, occurrenceId: Long,
        expectedUpdatedAt: Long, symptomId: Long, previousDate: LocalDate, previousNotes: String,
        observedOn: LocalDate, notes: String
    ): Result<Boolean,AppError> = writeSymptom(SymptomEditScope(ownerId,vineyardId,blockId,occurrenceId,expectedUpdatedAt)) {
        diseaseOccurrenceDao.updateOwnedReferenceSymptom(
        ownerId, vineyardId, blockId, occurrenceId, expectedUpdatedAt, symptomId, previousDate, previousNotes,
        observedOn, notes
        ) == 1
    }

    override suspend fun removeOwnedReferenceSymptom(
        ownerId: Long, vineyardId: Long, blockId: Long, occurrenceId: Long,
        expectedUpdatedAt: Long, symptomId: Long, previousDate: LocalDate, previousNotes: String
    ): Result<Boolean,AppError> = writeSymptom(SymptomEditScope(ownerId,vineyardId,blockId,occurrenceId,expectedUpdatedAt)) {
        diseaseOccurrenceDao.removeOwnedReferenceSymptom(
        ownerId, vineyardId, blockId, occurrenceId, expectedUpdatedAt, symptomId, previousDate, previousNotes
        ) == 1
    }

    override fun observePredefinedDiseases(): Flow<List<DiseaseDomainModel>> =
        diseaseDao.observePredefinedDiseases().map { rows -> rows.map(diseaseMapper::toDomain) }


    override fun observeDiseaseCatalog(): Flow<List<DiseaseDomainModel>> =
        workspaceCatalogue.observeDiseases()

    override fun observeSymptoms(): Flow<List<SymptomDomainModel>> =
        workspaceCatalogue.observeSymptoms()

    override fun observeDiseaseOccurrences(
        blockId: Long
    ): Flow<List<DiseaseOccurrenceDomainModel>> {
        return diseaseOccurrenceDao
            .observeOccurrencesForBlock(blockId)
            .map { entities ->
                entities.map(
                    diseaseOccurrenceMapper::toDomain
                )
            }
    }

    override fun observeActiveAlerts(
        vineyardId: Long
    ): Flow<List<DiseaseAlertDomainModel>> {
        return diseaseAlertDao
            .observeActiveAlerts(vineyardId)
            .map { entities ->
                entities.map(
                    diseaseAlertMapper::toDomain
                )
            }
    }

    override suspend fun getDiseaseOccurrence(
        occurrenceId: Long
    ): DiseaseOccurrenceDomainModel? {
        return diseaseOccurrenceDao
            .getDiseaseOccurrenceById(occurrenceId)
            ?.let(diseaseOccurrenceMapper::toDomain)
    }

    override suspend fun deleteOwnedBlockOccurrence(
        ownerId: Long, vineyardId: Long, blockId: Long, occurrenceId: Long, expectedUpdatedAt: Long
    ): Boolean = diseaseOccurrenceDao.deleteOwnedBlockOccurrence(
        ownerId, vineyardId, blockId, occurrenceId, expectedUpdatedAt
    ) == 1

    override suspend fun deleteDiseaseOccurrence(
        occurrenceId: Long
    ) {
        diseaseOccurrenceDao
            .deleteDiseaseOccurrenceById(occurrenceId)
    }


    override suspend fun getDisease(diseaseId: Long): DiseaseDomainModel? =
        workspaceCatalogue.getDisease(diseaseId)

    override suspend fun createDisease(disease: DiseaseDomainModel): Long =
        workspaceCatalogue.createDisease(disease)

    override suspend fun updateDisease(disease: DiseaseDomainModel): Boolean =
        workspaceCatalogue.updateDisease(disease)

    override suspend fun deleteDisease(diseaseId: Long): Boolean =
        workspaceCatalogue.deleteDisease(diseaseId)

    override suspend fun isDiseaseReferenced(diseaseId: Long): Boolean =
        workspaceCatalogue.isDiseaseReferenced(diseaseId)
}
