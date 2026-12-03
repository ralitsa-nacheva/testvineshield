package com.rncoding.testvineshield.core.domain.datamodels

import com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus
import kotlinx.datetime.LocalDate

data class BlockDiseaseObservation(
    val id: Long,
    val diseaseName: String,
    val observedOn: LocalDate,
    val severity: Int,
    val status: DiseaseOccurrenceStatus,
    val notes: String?,
    val curedAt: LocalDate?,
    val updatedAt: Long,
    val diseaseCode: String?,
    val referenceSymptoms: List<ObservedReferenceSymptom> = emptyList(),
    val diseaseId: Long = 0,
    val isPredefined: Boolean = true,
    val catalogueSymptoms: List<RecordedCatalogueSymptom> = emptyList()
)

data class ObservedReferenceSymptom(val symptomId: Long, val kind: ReferenceSymptom, val observedOn: LocalDate, val notes: String)

data class RecordedCatalogueSymptom(val occurrenceId: Long, val symptomId: Long,
    val name: String, val observedOn: LocalDate, val notes: String)
