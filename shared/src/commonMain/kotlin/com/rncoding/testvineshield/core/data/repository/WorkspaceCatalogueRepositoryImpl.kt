package com.rncoding.testvineshield.core.data.repository

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.rncoding.testvineshield.core.data.local.database.VineshieldDatabase
import com.rncoding.testvineshield.core.data.local.mappers.DiseaseMapper
import com.rncoding.testvineshield.core.data.local.mappers.SymptomMapper
import com.rncoding.testvineshield.core.domain.auth.AuthenticatedUserSource
import com.rncoding.testvineshield.core.domain.validation.DiseaseValidator
import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.repository.WorkspaceCatalogueRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceCatalogueRepositoryImpl(
    private val database: VineshieldDatabase,
    private val authenticatedUser: AuthenticatedUserSource,
    private val diseaseMapper: DiseaseMapper,
    private val symptomMapper: SymptomMapper
) : WorkspaceCatalogueRepository {
    private val dao get() = database.workspaceCatalogueDao()

    override fun observeDiseases(): Flow<List<DiseaseDomainModel>> = authenticatedUser.observeUser().flatMapLatest { user ->
        if (user == null) flowOf(emptyList()) else dao.observeDiseases(user.userId).map { rows ->
            if (authenticatedUser.currentUserOrNull() !== user) emptyList() else rows.map(diseaseMapper::toDomain)
        }
    }
    override fun observeSymptoms(): Flow<List<SymptomDomainModel>> = authenticatedUser.observeUser().flatMapLatest { user ->
        if (user == null) flowOf(emptyList()) else dao.observeSymptoms(user.userId).map { rows ->
            if (authenticatedUser.currentUserOrNull() !== user) emptyList() else rows.map(symptomMapper::toDomain)
        }
    }

    private suspend fun <T> scoped(block: suspend (Long, Long) -> T): T {
        val user = checkNotNull(authenticatedUser.currentUserOrNull()) { "No active session." }
        return database.useWriterConnection { connection ->
            connection.immediateTransaction {
                check(authenticatedUser.currentUserOrNull() === user) { "Session changed." }
                val workspace = checkNotNull(dao.workspaceForOwner(user.userId)) { "Workspace unavailable." }
                val result = block(user.userId, workspace)
                check(authenticatedUser.currentUserOrNull() === user) { "Session changed." }
                result
            }
        }
    }
    override suspend fun getDisease(id: Long): DiseaseDomainModel? = scoped { owner, _ ->
        dao.getDisease(owner, id)?.let(diseaseMapper::toDomain)
    }
    override suspend fun createDisease(value: DiseaseDomainModel): Long = scoped { _, workspace ->
        require(value.diseaseId == 0L)
        require(DiseaseValidator().validate(value) == null)
        require(value.name.isNotBlank())
        dao.insertDisease(diseaseMapper.toEntity(value).copy(workspaceId = workspace, isPredefined = false))
    }
    override suspend fun updateDisease(value: DiseaseDomainModel): Boolean = scoped { owner, _ ->
        require(value.diseaseId > 0L)
        require(DiseaseValidator().validate(value) == null)
        require(value.name.isNotBlank())
        dao.updateDisease(owner, value.diseaseId, value.code, value.name, value.description, value.vectors,
            value.factors, value.treatmentSuggestion) == 1
    }
    override suspend fun deleteDisease(id: Long): Boolean = scoped { owner, _ -> dao.deleteDisease(owner, id) == 1 }
    override suspend fun isDiseaseReferenced(id: Long): Boolean = scoped { owner, _ ->
        dao.getDisease(owner, id) != null && dao.isDiseaseReferenced(id)
    }
    override suspend fun createSymptom(value: SymptomDomainModel): Long = scoped { _, workspace ->
        require(value.symptomId == 0L && !value.isPredefined)
        require(value.name.isNotBlank() && ReferenceSymptom.entries.none { it.code == value.code })
        dao.insertSymptom(symptomMapper.toEntity(value).copy(workspaceId = workspace))
    }
    override suspend fun updateSymptom(value: SymptomDomainModel): Boolean = scoped { owner, _ ->
        require(value.symptomId > 0L && !value.isPredefined)
        require(value.name.isNotBlank() && ReferenceSymptom.entries.none { it.code == value.code })
        dao.updateSymptom(owner, value.symptomId, value.code, value.name, value.plantPart, value.phenologicalStage, value.notes) == 1
    }
    override suspend fun deleteSymptom(id: Long): Boolean = scoped { owner, _ -> dao.deleteSymptom(owner, id) == 1 }
}
