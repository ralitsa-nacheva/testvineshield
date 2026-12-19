package com.rncoding.testvineshield.core.data.disease_risk

import kotlinx.coroutines.flow.Flow
import kotlinx.datetime.LocalDate
import com.rncoding.testvineshield.core.domain.disease_risk.MonitoringDraftSaveOutcome
import com.rncoding.testvineshield.core.data.local.database.daos.DiseaseRiskMonitoringConfigurationDao
import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskEvaluationCoordinator
import kotlinx.coroutines.flow.map
import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskModelType
import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskMonitoringConfiguration
import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskMonitoringConfigurationRepository

class DiseaseRiskMonitoringConfigurationRepositoryImpl internal constructor(
    private val dao: DiseaseRiskMonitoringConfigurationDao,
    private val coordinator: DiseaseRiskEvaluationCoordinator,
    private val writer:com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskMonitoringConfigurationWriter
) : DiseaseRiskMonitoringConfigurationRepository {
    constructor(dao:DiseaseRiskMonitoringConfigurationDao,coordinator:DiseaseRiskEvaluationCoordinator,database:androidx.room.RoomDatabase,
        sessions:com.rncoding.testvineshield.core.domain.security.SessionManager,clock:com.rncoding.testvineshield.core.domain.time.AppClock):
        this(dao,coordinator,com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskMonitoringConfigurationWriter(
            com.rncoding.testvineshield.core.data.disease_risk.alerts.RoomRiskSnapshotTransactions(database),sessions,clock))
    override suspend fun saveBotrytisDraft(ownerId:Long,vineyardId:Long,blockId:Long,startDate:LocalDate):MonitoringDraftSaveOutcome =
        coordinator.withExclusiveEvaluation {writer.saveBotrytisDraft(ownerId,vineyardId,blockId,startDate)}

    override fun observeConfigurationsForVineyard(vineyardId: Long): Flow<List<DiseaseRiskMonitoringConfiguration>> =
        dao.observeConfigurationsForVineyard(vineyardId).map { rows -> rows.map(DiseaseRiskMonitoringConfigurationMapper::toDomain) }


    override suspend fun getConfiguration(
        vineyardId: Long,
        blockId: Long,
        diseaseId: Long,
        modelType: DiseaseRiskModelType
    ): DiseaseRiskMonitoringConfiguration? {

        val entity = dao.getConfiguration(
            vineyardId = vineyardId,
            blockId = blockId,
            diseaseId = diseaseId,
            modelType = modelType.name
        )

        return entity?.let(
            DiseaseRiskMonitoringConfigurationMapper::toDomain
        )
    }

    override suspend fun saveConfiguration(configuration:DiseaseRiskMonitoringConfiguration) {
        coordinator.withExclusiveEvaluation {writer.save(configuration)}
    }
    override suspend fun deleteConfiguration(vineyardId:Long,blockId:Long,diseaseId:Long,modelType:DiseaseRiskModelType) {
        coordinator.withExclusiveEvaluation {writer.delete(vineyardId,blockId,diseaseId,modelType)}
    }

    override suspend fun getEnabledConfigurationsForVineyard(
        vineyardId: Long
    ): List<DiseaseRiskMonitoringConfiguration> {
        return dao.getEnabledConfigurationsForVineyard(vineyardId)
            .map(DiseaseRiskMonitoringConfigurationMapper::toDomain)
    }

}
