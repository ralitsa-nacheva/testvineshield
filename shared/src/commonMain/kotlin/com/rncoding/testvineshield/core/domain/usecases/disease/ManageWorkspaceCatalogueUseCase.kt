package com.rncoding.testvineshield.core.domain.usecases.disease

import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.repository.WorkspaceCatalogueRepository
import com.rncoding.testvineshield.core.domain.validation.DiseaseValidator

/** Normalize once and return actionable, secret-free validation results. */
class ManageWorkspaceCatalogueUseCase(private val repository: WorkspaceCatalogueRepository) {
    suspend operator fun invoke(ownerId: Long, change: CatalogueChange): Result<Unit, CatalogueError> {
        fun invalid(reason: CatalogueFailure): Result<Unit, CatalogueError> = Result.Error(CatalogueError(reason))
        val normalized = when (change) {
            is CatalogueChange.SaveDisease -> {
                val d = change.value
                if (d.name.isBlank()) return invalid(CatalogueFailure.NameRequired)
                if (listOf(d.name, d.code.orEmpty()).any { it.length > 200 } ||
                    listOf(d.description,d.vectors,d.factors,d.treatmentSuggestion).any { it.length > 10000 })
                    return invalid(CatalogueFailure.TooLong)
                if (d.isPredefined) return invalid(CatalogueFailure.Protected)
                if (DiseaseValidator().validate(d) != null) return invalid(CatalogueFailure.ReservedCode)
                change.copy(value = d.copy(code = d.code?.trim()?.takeIf { it.isNotEmpty() }, name = d.name.trim(),
                    description = d.description.trim(), vectors = d.vectors.trim(), factors = d.factors.trim(),
                    treatmentSuggestion = d.treatmentSuggestion.trim()))
            }
            is CatalogueChange.SaveSymptom -> {
                val s = change.value
                if (s.name.isBlank()) return invalid(CatalogueFailure.NameRequired)
                if (listOf(s.name,s.code.orEmpty(),s.plantPart).any { it.length > 200 } || s.notes.length > 10000)
                    return invalid(CatalogueFailure.TooLong)
                if (s.isPredefined) return invalid(CatalogueFailure.Protected)
                if (ReferenceSymptom.entries.any { it.code == s.code?.trim() }) return invalid(CatalogueFailure.ReservedCode)
                change.copy(value = s.copy(code = s.code?.trim()?.takeIf { it.isNotEmpty() }, name = s.name.trim(),
                    plantPart = s.plantPart.trim(), notes = s.notes.trim()))
            }
            else -> change
        }
        return repository.applyChange(ownerId, normalized)
    }
}
