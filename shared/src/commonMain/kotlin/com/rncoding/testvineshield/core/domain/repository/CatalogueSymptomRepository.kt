package com.rncoding.testvineshield.core.domain.repository

import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.error.*
import kotlinx.datetime.LocalDate

interface CatalogueSymptomRepository {
    suspend fun save(ownerId: Long,vineyardId: Long,blockId: Long,parent: BlockDiseaseObservation,
        symptomId: Long,original: RecordedCatalogueSymptom?,date: LocalDate,notes: String): Result<Unit,AppError>
    suspend fun remove(ownerId: Long,vineyardId: Long,blockId: Long,parent: BlockDiseaseObservation,
        original: RecordedCatalogueSymptom): Result<Unit,AppError>
}
