package com.rncoding.testvineshield.core.domain.repository

import com.rncoding.testvineshield.core.domain.datamodels.DiseaseDomainModel
import com.rncoding.testvineshield.core.domain.datamodels.SymptomDomainModel
import kotlinx.coroutines.flow.Flow

/** Scope is derived from the authenticated account, never supplied by a form or imported record. */
interface WorkspaceCatalogueRepository {
    fun observeDiseases(): Flow<List<DiseaseDomainModel>>
    fun observeSymptoms(): Flow<List<SymptomDomainModel>>
    suspend fun getDisease(id: Long): DiseaseDomainModel?
    suspend fun createDisease(value: DiseaseDomainModel): Long
    suspend fun updateDisease(value: DiseaseDomainModel): Boolean
    suspend fun deleteDisease(id: Long): Boolean
    suspend fun isDiseaseReferenced(id: Long): Boolean
    suspend fun createSymptom(value: SymptomDomainModel): Long
    suspend fun updateSymptom(value: SymptomDomainModel): Boolean
    suspend fun deleteSymptom(id: Long): Boolean
}
