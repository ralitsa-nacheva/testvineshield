package com.rncoding.testvineshield.core.presentation.disease_observations

import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.repository.WorkspaceCatalogueRepository
import com.rncoding.testvineshield.core.domain.usecases.disease.RecordCatalogueSymptomUseCase
import com.rncoding.testvineshield.core.domain.datamodels.ObservedReferenceSymptom
import com.rncoding.testvineshield.core.domain.datamodels.ReferenceSymptom
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rncoding.testvineshield.core.domain.auth.AuthenticatedUserProvider
import com.rncoding.testvineshield.core.domain.datamodels.BlockDiseaseObservation
import com.rncoding.testvineshield.core.domain.datamodels.DiseaseDomainModel
import com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus
import com.rncoding.testvineshield.core.domain.usecases.disease.ChangeDiseaseOccurrenceStatusUseCase
import com.rncoding.testvineshield.core.domain.error.UnexpectedError
import com.rncoding.testvineshield.core.domain.error.AppError
import com.rncoding.testvineshield.core.domain.usecases.disease.EditDiseaseOccurrenceDetailsUseCase
import com.rncoding.testvineshield.core.domain.error.Result
import com.rncoding.testvineshield.core.domain.repository.DiseaseRepository
import com.rncoding.testvineshield.core.domain.usecases.disease.CreateDiseaseOccurrenceUseCase
import com.rncoding.testvineshield.core.domain.usecases.disease.RecordReferenceSymptomUseCase
import com.rncoding.testvineshield.core.domain.datamodels.CompletedBlockActivity
import com.rncoding.testvineshield.core.domain.datamodels.LinkedObservationActivity
import com.rncoding.testvineshield.core.domain.usecases.disease.ObservationActivityLinkUseCase
import com.rncoding.testvineshield.core.domain.usecases.disease.DeleteOwnedBlockOccurrenceUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate

data class DiseaseObservationsKey(val ownerId: Long, val vineyardId: Long, val blockId: Long)

data class ObservationDialog(
    val observation: BlockDiseaseObservation,
    val kind: Kind,
    val activityToUnlink: LinkedObservationActivity? = null,
    val symptomToChange: ObservedReferenceSymptom? = null,
    val catalogueSymptom: RecordedCatalogueSymptom? = null
) {
    enum class Kind { DETAILS, STATUS, REFERENCE_SYMPTOM, REMOVE_REFERENCE_SYMPTOM, LINK_ACTIVITY, UNLINK_ACTIVITY, DELETE, CATALOGUE_SYMPTOM, REMOVE_CATALOGUE_SYMPTOM }
}

data class DiseaseObservationsState(
    val loading: Boolean = true,
    val loadError: ObservationIssue? = null,
    val observations: List<BlockDiseaseObservation> = emptyList(),
    val diseases: List<DiseaseDomainModel> = emptyList(),
    val completedActivities: List<CompletedBlockActivity> = emptyList(),
    val activityLinks: Map<Long, List<LinkedObservationActivity>> = emptyMap(),
    val saving: Boolean = false,
    val saveError: ObservationIssue? = null,
    val lastSavedId: Long? = null,
    val dialog: ObservationDialog? = null,
    val dialogError: ObservationIssue? = null,
    val catalogue: WorkspaceCatalogue? = null
)

private data class ObservationNotebookData(
    val observations: List<BlockDiseaseObservation>,
    val diseases: List<DiseaseDomainModel>,
    val completedActivities: List<CompletedBlockActivity>,
    val activityLinks: Map<Long, List<LinkedObservationActivity>>,
    val catalogue: WorkspaceCatalogue? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
class BlockDiseaseObservationsViewModel(
    private val key: DiseaseObservationsKey,
    private val users: AuthenticatedUserProvider,
    private val repository: DiseaseRepository,
    private val create: CreateDiseaseOccurrenceUseCase,
    private val changeStatus: ChangeDiseaseOccurrenceStatusUseCase,
    private val editDetails: EditDiseaseOccurrenceDetailsUseCase,
    private val recordReferenceSymptom: RecordReferenceSymptomUseCase,
    private val activityLink: ObservationActivityLinkUseCase,
    private val deleteOccurrence: DeleteOwnedBlockOccurrenceUseCase,
    private val catalogueSymptom: RecordCatalogueSymptomUseCase? = null,
    private val catalogueRepository: WorkspaceCatalogueRepository? = null
) : ViewModel() {
    private val _state = MutableStateFlow(DiseaseObservationsState())
    val state = _state.asStateFlow()
    private var loadJob: Job? = null
    private var saveJob: Job? = null
    private var generation = 0L

    init { reload() }

    fun reload() {
        if (loadJob?.isActive == true || _state.value.saving) return
        _state.value = DiseaseObservationsState()
        loadJob = viewModelScope.launch {
            users.observeUser().flatMapLatest { user ->
                generation++
                saveJob?.cancel()
                _state.value = DiseaseObservationsState()
                if (user?.userId != key.ownerId) flowOf<ObservationNotebookData?>(null)
                else combine(
                    repository.observeOwnedBlockOccurrences(key.ownerId, key.vineyardId, key.blockId),
                    repository.observeDiseaseCatalog(),
                    repository.observeCompletedActivitiesForLink(key.ownerId, key.vineyardId, key.blockId),
                    repository.observeOwnedOccurrenceActivityLinks(key.ownerId, key.vineyardId, key.blockId),
                    catalogueRepository?.observeCatalogue() ?: flowOf<WorkspaceCatalogue?>(null)
                ) { observations, diseases, activities, links, catalogue ->
                    ObservationNotebookData(observations, diseases, activities, links.groupBy { it.occurrenceId },catalogue)
                }
            }.buffer(0).catch { error ->
                if (error is CancellationException) throw error
                saveJob?.cancel()
                _state.value = DiseaseObservationsState(loading = false, loadError = ObservationIssue.LoadFailed)
            }.collect { data ->
                if (data == null) {
                    saveJob?.cancel()
                    _state.value = DiseaseObservationsState(loading = false, loadError = ObservationIssue.SessionUnavailable)
                } else {
                    _state.update {
                        it.copy(
                            loading = false, loadError = null, observations = data.observations,
                            diseases = data.diseases, completedActivities = data.completedActivities,
                            activityLinks = data.activityLinks,catalogue = data.catalogue
                        )
                    }
                }
            }
        }
    }

    fun openDialog(observationId: Long, kind: ObservationDialog.Kind, symptom: ObservedReferenceSymptom? = null) {
        val current = _state.value
        if (current.saving || current.loadError != null || current.dialog != null) return
        val observation = current.observations.firstOrNull { it.id == observationId } ?: return
        _state.update { it.copy(dialog = ObservationDialog(observation, kind, symptomToChange = symptom), dialogError = null) }
    }

    fun openCatalogueDialog(observation: BlockDiseaseObservation,existing: RecordedCatalogueSymptom? = null,remove: Boolean = false) {
        val current = _state.value
        if (current.saving || current.loadError != null || current.dialog != null || observation.isPredefined) return
        _state.update { it.copy(dialog = ObservationDialog(observation,
            if (remove) ObservationDialog.Kind.REMOVE_CATALOGUE_SYMPTOM else ObservationDialog.Kind.CATALOGUE_SYMPTOM,
            catalogueSymptom = existing),dialogError = null) }
    }
    fun saveCatalogueSymptom(symptomId: Long,date: LocalDate,notes: String) {
        val original = _state.value.dialog?.catalogueSymptom
        saveDialog(ObservationDialog.Kind.CATALOGUE_SYMPTOM) { parent ->
            checkNotNull(catalogueSymptom)(key.ownerId,key.vineyardId,key.blockId,parent,symptomId,original,date,notes)
        }
    }
    fun removeCatalogueSymptom() {
        val original = _state.value.dialog?.catalogueSymptom ?: return
        saveDialog(ObservationDialog.Kind.REMOVE_CATALOGUE_SYMPTOM) { parent ->
            checkNotNull(catalogueSymptom).remove(key.ownerId,key.vineyardId,key.blockId,parent,original)
        }
    }

    fun closeDialog() {
        if (_state.value.saving) return
        _state.update { it.copy(dialog = null, dialogError = null) }
    }

    fun saveStatus(status: DiseaseOccurrenceStatus) {
        saveDialog(ObservationDialog.Kind.STATUS) { observation ->
            changeStatus(key.ownerId, key.vineyardId, key.blockId, observation, status)
        }
    }

    fun saveDetails(date: LocalDate, severity: Int, notes: String) {
        saveDialog(ObservationDialog.Kind.DETAILS) { observation ->
            editDetails(key.ownerId, key.vineyardId, key.blockId, observation, date, severity, notes)
        }
    }

    fun saveReferenceSymptom(kind: ReferenceSymptom, date: LocalDate, notes: String) {
        val existing = _state.value.dialog?.symptomToChange
        saveDialog(ObservationDialog.Kind.REFERENCE_SYMPTOM) { observation ->
            recordReferenceSymptom(key.ownerId, key.vineyardId, key.blockId, observation, kind, existing, date, notes)
        }
    }

    fun removeReferenceSymptom() {
        val existing = _state.value.dialog?.symptomToChange ?: return
        saveDialog(ObservationDialog.Kind.REMOVE_REFERENCE_SYMPTOM) { observation ->
            recordReferenceSymptom.remove(key.ownerId, key.vineyardId, key.blockId, observation, existing)
        }
    }

    fun saveActivityLink(activity: CompletedBlockActivity) {
        saveDialog(ObservationDialog.Kind.LINK_ACTIVITY) { observation ->
            activityLink.link(key.ownerId, key.vineyardId, key.blockId, observation, activity)
        }
    }

    fun openUnlinkDialog(link: LinkedObservationActivity) {
        val current = _state.value
        if (current.saving || current.loadError != null || current.dialog != null) return
        val observation = current.observations.firstOrNull { it.id == link.occurrenceId } ?: return
        _state.update {
            it.copy(
                dialog = ObservationDialog(observation, ObservationDialog.Kind.UNLINK_ACTIVITY, link),
                dialogError = null
            )
        }
    }

    fun removeActivityLink() {
        val link = _state.value.dialog?.activityToUnlink ?: return
        saveDialog(ObservationDialog.Kind.UNLINK_ACTIVITY) { observation ->
            activityLink.unlink(key.ownerId, key.vineyardId, key.blockId, observation.id, link.activityId)
        }
    }

    fun deleteObservation() {
        saveDialog(ObservationDialog.Kind.DELETE) { observation ->
            deleteOccurrence(key.ownerId, key.vineyardId, key.blockId, observation)
        }
    }

    private fun saveDialog(
        kind: ObservationDialog.Kind,
        write: suspend (BlockDiseaseObservation) -> Result<Unit, AppError>
    ) {
        val current = _state.value
        val dialog = current.dialog ?: return
        if (current.saving || current.loadError != null || dialog.kind != kind) return
        _state.update { it.copy(saving = true, dialogError = null) }
        val ticket = generation
        val expectedUser = users.currentUserOrNull()
        saveJob = viewModelScope.launch {
            try {
                val result = write(dialog.observation)
                currentCoroutineContext().ensureActive()
                if (ticket != generation || users.currentUserOrNull() !== expectedUser) return@launch
                when (result) {
                    is Result.Success -> _state.update { it.copy(dialog = null) }
                    is Result.Error -> _state.update { it.copy(dialogError = ObservationIssue.Failure(result.error)) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (ticket == generation) _state.update { it.copy(dialogError = ObservationIssue.Failure(UnexpectedError(error))) }
            } finally {
                if (ticket == generation) _state.update { it.copy(saving = false) }
            }
        }
    }

    fun save(diseaseId: Long, date: LocalDate, severity: Int, notes: String) {
        val current = _state.value
        if (current.loading || current.saving || current.loadError != null ||
            current.diseases.none { it.diseaseId == diseaseId }
        ) return
        _state.update { it.copy(saving = true, saveError = null) }
        val ticket = generation
        val expectedUser = users.currentUserOrNull()
        saveJob = viewModelScope.launch {
            try {
                val result = create(key.ownerId, key.vineyardId, key.blockId, diseaseId, date, severity, notes)
                currentCoroutineContext().ensureActive()
                if (ticket != generation || users.currentUserOrNull() !== expectedUser) return@launch
                when (result) {
                    is Result.Success -> _state.update { it.copy(lastSavedId = result.data) }
                    is Result.Error -> _state.update { it.copy(saveError = ObservationIssue.Failure(result.error)) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (ticket == generation) _state.update { it.copy(saveError = ObservationIssue.Failure(UnexpectedError(error))) }
            } finally {
                if (ticket == generation) _state.update { it.copy(saving = false) }
            }
        }
    }
}
