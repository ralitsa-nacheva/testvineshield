package com.rncoding.testvineshield.core.presentation.disease_catalogue

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rncoding.testvineshield.core.domain.auth.AuthenticatedUserSource
import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.datamodels.enums.PhenologicalStage
import com.rncoding.testvineshield.core.domain.error.CatalogueFailure
import com.rncoding.testvineshield.core.domain.error.Result
import com.rncoding.testvineshield.core.domain.repository.WorkspaceCatalogueRepository
import com.rncoding.testvineshield.core.domain.usecases.disease.ManageWorkspaceCatalogueUseCase
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

sealed interface CatalogueDraft {
    data class Disease(val value: DiseaseDomainModel, val original: DiseaseDomainModel?) : CatalogueDraft
    data class Symptom(val value: SymptomDomainModel, val original: SymptomDomainModel?) : CatalogueDraft
}
data class CatalogueManagerState(
    val loading: Boolean = true, val catalogue: WorkspaceCatalogue? = null,
    val draft: CatalogueDraft? = null, val busy: Boolean = false,
    val issue: CatalogueFailure? = null, val saved: Boolean = false,
    val deletion: CatalogueChange? = null, val discard: Boolean = false,
    val legacyConfirmation: LegacyCataloguePreview? = null,
    val linkDiseaseId: Long? = null
)
class WorkspaceCatalogueViewModel(
    private val ownerId: Long,
    private val repository: WorkspaceCatalogueRepository,
    private val manage: ManageWorkspaceCatalogueUseCase,
    private val auth: AuthenticatedUserSource
) : ViewModel() {
    private val mutable = MutableStateFlow(CatalogueManagerState())
    val state = mutable.asStateFlow()
    private var loadJob: Job? = null
    private var mutation: Job? = null
    private var generation = 0L
    init { reload() }
    fun reload() {
        if (mutable.value.busy) return
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            auth.observeUser().collectLatest { user ->
                generation++
                mutation?.cancel()
                mutable.value = CatalogueManagerState()
                if (user == null || user.userId != ownerId) {
                    mutable.value = CatalogueManagerState(loading = false, issue = CatalogueFailure.NotAllowed)
                } else try {
                    repository.observeCatalogue().collect { data ->
                        if (auth.currentUserOrNull() !== user) return@collect
                        mutable.value = mutable.value.copy(loading = false, catalogue = data)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    mutable.value = mutable.value.copy(loading = false, issue = CatalogueFailure.Unavailable)
                }
            }
        }
    }
    private fun editable() = !mutable.value.loading && !mutable.value.busy && mutable.value.catalogue != null &&
        auth.currentUserOrNull()?.userId == ownerId
    fun newDisease() {
        if (!editable()) return
        mutable.value = mutable.value.copy(draft = CatalogueDraft.Disease(DiseaseDomainModel(0,null,"","","","",""),null),issue = null,saved = false)
    }
    fun newSymptom() {
        if (!editable()) return
        mutable.value = mutable.value.copy(draft = CatalogueDraft.Symptom(SymptomDomainModel(0,null,"","",PhenologicalStage.LEAF_DEVELOPMENT,""),null),issue = null,saved = false)
    }
    fun editDisease(value: DiseaseDomainModel) {
        if (!editable() || value.isPredefined) return
        mutable.value = mutable.value.copy(draft = CatalogueDraft.Disease(value,value),issue = null,saved = false)
    }
    fun editSymptom(value: SymptomDomainModel) {
        if (!editable() || value.isPredefined) return
        mutable.value = mutable.value.copy(draft = CatalogueDraft.Symptom(value,value),issue = null,saved = false)
    }
    fun diseaseField(field: Int, text: String) {
        if (!editable()) return
        val draft = mutable.value.draft as? CatalogueDraft.Disease ?: return
        val value = when(field) {
            0 -> draft.value.copy(name = text); 1 -> draft.value.copy(code = text.takeIf { it.isNotBlank() })
            2 -> draft.value.copy(description = text); 3 -> draft.value.copy(vectors = text)
            4 -> draft.value.copy(factors = text); else -> draft.value.copy(treatmentSuggestion = text)
        }
        mutable.value = mutable.value.copy(draft = draft.copy(value = value), issue = null)
    }
    fun symptomField(field: Int, text: String) {
        if (!editable()) return
        val draft = mutable.value.draft as? CatalogueDraft.Symptom ?: return
        val value = when(field) {
            0 -> draft.value.copy(name = text); 1 -> draft.value.copy(code = text.takeIf { it.isNotBlank() })
            2 -> draft.value.copy(plantPart = text); else -> draft.value.copy(notes = text)
        }
        mutable.value = mutable.value.copy(draft = draft.copy(value = value),issue = null)
    }
    fun stage(value: PhenologicalStage) {
        if (!editable()) return
        val draft = mutable.value.draft as? CatalogueDraft.Symptom ?: return
        mutable.value = mutable.value.copy(draft = draft.copy(value = draft.value.copy(phenologicalStage = value)))
    }
    fun requestDiscard() { if (editable()) mutable.value = mutable.value.copy(discard = true) }
    fun discard() { if (editable()) mutable.value = mutable.value.copy(draft = null,discard = false,issue = null) }
    fun requestLegacyAssignment() {
        val summary = mutable.value.catalogue?.legacy ?: return
        if (!editable() || !summary.canAssign || !summary.hasEntries || mutation?.isActive == true) return
        val ticket = generation
        val user = auth.currentUserOrNull() ?: return
        mutable.value = mutable.value.copy(busy = true,issue = null,saved = false)
        mutation = viewModelScope.launch {
            try {
                val result = repository.previewLegacy(ownerId)
                if (ticket != generation || auth.currentUserOrNull() !== user) return@launch
                mutable.value = when(result) {
                    is Result.Success -> mutable.value.copy(busy = false,legacyConfirmation = result.data)
                    is Result.Error -> mutable.value.copy(busy = false,issue = result.error.reason)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (ticket == generation && auth.currentUserOrNull() === user)
                    mutable.value = mutable.value.copy(busy = false,issue = CatalogueFailure.Unavailable)
            }
        }
    }
    fun confirmLegacyAssignment() { mutable.value.legacyConfirmation?.let { execute(CatalogueChange.AssignLegacy(it)) } }
    fun cancelDialog() { if (!mutable.value.busy) mutable.value = mutable.value.copy(deletion = null,discard = false,legacyConfirmation = null) }
    fun save() {
        val change = when(val d = mutable.value.draft) {
            is CatalogueDraft.Disease -> CatalogueChange.SaveDisease(d.value,d.original)
            is CatalogueDraft.Symptom -> CatalogueChange.SaveSymptom(d.value,d.original)
            null -> return
        }
        execute(change,closeEditor = true)
    }
    fun requestDelete(change: CatalogueChange) {
        if (editable() && (change is CatalogueChange.DeleteDisease || change is CatalogueChange.DeleteSymptom))
            mutable.value = mutable.value.copy(deletion = change,issue = null,saved = false)
    }
    fun confirmDelete() { mutable.value.deletion?.let { execute(it) } }
    fun links(id: Long?) { if (editable()) mutable.value = mutable.value.copy(linkDiseaseId = id) }
    fun link(disease: DiseaseDomainModel, symptom: SymptomDomainModel, linked: Boolean) {
        val data = mutable.value.catalogue ?: return
        val old = CatalogueLink(disease.diseaseId,symptom.symptomId) in data.links
        execute(CatalogueChange.SetLink(disease,symptom,old,linked))
    }
    private fun execute(change: CatalogueChange,closeEditor: Boolean = false) {
        if (!editable() || mutation?.isActive == true) return
        val ticket = generation
        val user = auth.currentUserOrNull() ?: return
        mutable.value = mutable.value.copy(busy = true,issue = null,saved = false,deletion = null,legacyConfirmation = null)
        mutation = viewModelScope.launch {
            try {
                val result = manage(ownerId,change)
                if (generation != ticket || auth.currentUserOrNull() !== user) return@launch
                mutable.value = when(result) {
                    is Result.Success -> mutable.value.copy(busy = false,saved = true,
                        draft = if (closeEditor) null else mutable.value.draft)
                    is Result.Error -> mutable.value.copy(busy = false,issue = result.error.reason)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (generation == ticket && auth.currentUserOrNull() === user)
                    mutable.value = mutable.value.copy(busy = false,issue = CatalogueFailure.Unavailable)
            }
        }
    }
}
