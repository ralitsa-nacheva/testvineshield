package com.rncoding.testvineshield.core.data.repository

import kotlinx.coroutines.CancellationException
import com.rncoding.testvineshield.core.domain.error.CatalogueError
import com.rncoding.testvineshield.core.domain.error.CatalogueFailure
import com.rncoding.testvineshield.core.domain.error.Result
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

    override fun observeCatalogue(): Flow<WorkspaceCatalogue> = authenticatedUser.observeUser().flatMapLatest { user ->
        if (user == null) flowOf(WorkspaceCatalogue(emptyList(),emptyList(),emptyList(),LegacyCatalogueSummary(0,0,0)))
        else combine(dao.observeDiseases(user.userId), dao.observeSymptoms(user.userId),
            dao.observeLinks(user.userId), dao.observeLegacySummary()) { diseases, symptoms, links, legacy ->
            check(authenticatedUser.currentUserOrNull() === user) { "Session changed." }
            WorkspaceCatalogue(diseases.map(diseaseMapper::toDomain),symptoms.map(symptomMapper::toDomain),links,legacy)
        }
    }
    private class Rejected(val failure: CatalogueFailure) : IllegalStateException()
    private fun reject(reason: CatalogueFailure): Nothing = throw Rejected(reason)

    override suspend fun applyChange(ownerId: Long, change: CatalogueChange): Result<Unit, CatalogueError> = try {
        val expectedUser = authenticatedUser.currentUserOrNull()
        if (expectedUser == null || expectedUser.userId != ownerId) reject(CatalogueFailure.NotAllowed)
        scoped { owner, workspace ->
            if (owner != ownerId || authenticatedUser.currentUserOrNull() !== expectedUser) reject(CatalogueFailure.NotAllowed)
            suspend fun disease(expected: DiseaseDomainModel): com.rncoding.testvineshield.core.data.local.database.entities.DiseaseEntity {
                val row = dao.getDisease(owner,expected.diseaseId) ?: reject(CatalogueFailure.Conflict)
                if (row.isPredefined) reject(CatalogueFailure.Protected)
                if (row.workspaceId != workspace) reject(CatalogueFailure.NotAllowed)
                if (diseaseMapper.toDomain(row) != expected) reject(CatalogueFailure.Conflict)
                return row
            }
            suspend fun symptom(expected: SymptomDomainModel, allowBuiltIn: Boolean = false): com.rncoding.testvineshield.core.data.local.database.entities.SymptomEntity {
                val row = dao.getSymptom(owner,expected.symptomId) ?: reject(CatalogueFailure.Conflict)
                if (row.isPredefined && !allowBuiltIn) reject(CatalogueFailure.Protected)
                if (!row.isPredefined && row.workspaceId != workspace) reject(CatalogueFailure.NotAllowed)
                if (symptomMapper.toDomain(row) != expected) reject(CatalogueFailure.Conflict)
                return row
            }
            when(change) {
                is CatalogueChange.AssignLegacy -> {
                    val current = dao.legacySummary()
                    if (!current.canAssign) reject(CatalogueFailure.NotAllowed)
                    if (current != change.expected.summary || !current.hasEntries) reject(CatalogueFailure.Conflict)
                    if (dao.legacyDiseases().map(diseaseMapper::toDomain) != change.expected.diseases ||
                        dao.legacySymptoms().map(symptomMapper::toDomain) != change.expected.symptoms)
                        reject(CatalogueFailure.Conflict)
                    val diseases = dao.assignLegacyDiseases(owner,workspace)
                    val symptoms = dao.assignLegacySymptoms(owner,workspace)
                    if (diseases != current.diseases || symptoms != current.symptoms) reject(CatalogueFailure.Conflict)
                }
                is CatalogueChange.SaveDisease -> {
                    val d = change.value
                    if (d.isPredefined) reject(CatalogueFailure.Protected)
                    if (DiseaseValidator().validate(d) != null) reject(CatalogueFailure.ReservedCode)
                    if (change.expected == null) {
                        if (d.diseaseId != 0L) reject(CatalogueFailure.Conflict)
                        dao.insertDisease(diseaseMapper.toEntity(d).copy(workspaceId = workspace,isPredefined = false))
                    } else {
                        disease(change.expected)
                        if (d.diseaseId != change.expected.diseaseId) reject(CatalogueFailure.Conflict)
                        if (dao.updateDisease(owner,d.diseaseId,d.code,d.name,d.description,d.vectors,d.factors,d.treatmentSuggestion) != 1)
                            reject(CatalogueFailure.Conflict)
                    }
                }
                is CatalogueChange.DeleteDisease -> {
                    disease(change.expected)
                    if (dao.deleteDisease(owner,change.expected.diseaseId) != 1) reject(CatalogueFailure.InUse)
                }
                is CatalogueChange.SaveSymptom -> {
                    val v = change.value
                    if (v.isPredefined) reject(CatalogueFailure.Protected)
                    if (v.name.isBlank() || ReferenceSymptom.entries.any { it.code == v.code }) reject(CatalogueFailure.ReservedCode)
                    if (change.expected == null) {
                        if (v.symptomId != 0L) reject(CatalogueFailure.Conflict)
                        dao.insertSymptom(symptomMapper.toEntity(v).copy(workspaceId = workspace,isPredefined = false))
                    } else {
                        symptom(change.expected)
                        if (v.symptomId != change.expected.symptomId) reject(CatalogueFailure.Conflict)
                        if (dao.updateSymptom(owner,v.symptomId,v.code,v.name,v.plantPart,v.phenologicalStage,v.notes) != 1)
                            reject(CatalogueFailure.Conflict)
                    }
                }
                is CatalogueChange.DeleteSymptom -> {
                    symptom(change.expected)
                    if (dao.deleteSymptom(owner,change.expected.symptomId) != 1) reject(CatalogueFailure.InUse)
                }
                is CatalogueChange.SetLink -> {
                    disease(change.disease); symptom(change.symptom,allowBuiltIn = true)
                    if (dao.hasLink(change.disease.diseaseId,change.symptom.symptomId) != change.expectedLinked)
                        reject(CatalogueFailure.Conflict)
                    if (change.linked != change.expectedLinked) {
                        if (change.linked) {
                            dao.insertOwnedLink(owner,change.disease.diseaseId,change.symptom.symptomId)
                            if (!dao.hasLink(change.disease.diseaseId,change.symptom.symptomId)) reject(CatalogueFailure.Conflict)
                        } else if (dao.deleteOwnedLink(owner,change.disease.diseaseId,change.symptom.symptomId) != 1)
                            reject(CatalogueFailure.Conflict)
                    }
                }
            }
        }
        Result.Success(Unit)
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (error: Rejected) { Result.Error(CatalogueError(error.failure)) }
    catch (_: Exception) { Result.Error(CatalogueError(CatalogueFailure.Unavailable)) }

    override suspend fun previewLegacy(ownerId: Long): Result<LegacyCataloguePreview,CatalogueError> = try {
        val expectedUser = authenticatedUser.currentUserOrNull()
        if (expectedUser == null || expectedUser.userId != ownerId) reject(CatalogueFailure.NotAllowed)
        val preview = scoped { owner, _ ->
            if (owner != ownerId || authenticatedUser.currentUserOrNull() !== expectedUser) reject(CatalogueFailure.NotAllowed)
            val summary = dao.legacySummary()
            if (!summary.canAssign) reject(CatalogueFailure.NotAllowed)
            LegacyCataloguePreview(summary,dao.legacyDiseases().map(diseaseMapper::toDomain),
                dao.legacySymptoms().map(symptomMapper::toDomain))
        }
        Result.Success(preview)
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (error: Rejected) { Result.Error(CatalogueError(error.failure)) }
    catch (_: Exception) { Result.Error(CatalogueError(CatalogueFailure.Unavailable)) }
}
