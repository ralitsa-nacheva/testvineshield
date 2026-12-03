package com.rncoding.testvineshield.core.presentation.disease_catalogue

import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.datamodels.enums.PhenologicalStage
import com.rncoding.testvineshield.core.domain.error.CatalogueFailure
import com.rncoding.testvineshield.core.presentation.components.InfoHelp
import com.rncoding.testvineshield.core.presentation.components.RecordTopBar
import com.rncoding.testvineshield.core.presentation.root.LocalUserActivity
import com.rncoding.testvineshield.core.presentation.disease_observations.referenceSymptomName
import com.rncoding.testvineshield.core.presentation.root.userAction
import com.rncoding.testvineshield.core.presentation.vineyard_details.localizedStage
import com.rncoding.testvineshield.core.presentation.disease_observations.builtInDiseaseName
import com.rncoding.testvineshield.resources.*
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
fun WorkspaceCatalogueScreenRoot(ownerId: Long,onBack: () -> Unit) {
    val vm = koinViewModel<WorkspaceCatalogueViewModel>(key = "workspace-catalogue-$ownerId",parameters = { parametersOf(ownerId) })
    val state by vm.state.collectAsStateWithLifecycle()
    val activity = LocalUserActivity.current
    val back: () -> Unit = { if (!state.busy) { if (state.draft != null) vm.requestDiscard() else onBack() } }
    Scaffold(topBar = { RecordTopBar(stringResource(Res.string.catalogue_manage),back,enabled = !state.busy) }) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxHeight().widthIn(max = 720.dp).fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (state.loading || state.busy) item(key = "manager:progress",contentType = "manager:progress") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            state.issue?.let { issue -> item(key = "manager:issue",contentType = "manager:issue") {
                Text(catalogueIssue(issue),color = MaterialTheme.colorScheme.error)
                if (state.catalogue == null && !state.loading) TextButton(onClick = userAction(vm::reload)) { Text(stringResource(Res.string.retry)) }
            } }
            if (state.saved) item(key = "manager:saved",contentType = "manager:saved") { Text(stringResource(Res.string.catalogue_saved)) }
            when(val draft = state.draft) {
                is CatalogueDraft.Disease -> {
                    val d = draft.value
                    val values = listOf(d.name,d.code.orEmpty(),d.description,d.vectors,d.factors,d.treatmentSuggestion)
                    val labels = listOf(Res.string.catalogue_name_field,Res.string.catalogue_code_field,Res.string.catalogue_description_field,
                        Res.string.catalogue_vectors_field,Res.string.catalogue_factors_field,Res.string.catalogue_treatment_field)
                    items(values.indices.toList(),key = { "disease-field:$it" },contentType = { if (it < 2) "single-field" else "multiline-field" }) { i ->
                        OutlinedTextField(values[i],onValueChange = { text -> activity(); vm.diseaseField(i,text) },enabled = !state.busy,
                            singleLine = i < 2,label = { Text(stringResource(labels[i])) },modifier = Modifier.fillMaxWidth())
                    }
                    item(key = "disease-form:actions",contentType = "form:actions") { FormActions(!state.busy,vm::save,vm::requestDiscard) }
                }
                is CatalogueDraft.Symptom -> {
                    val s = draft.value
                    val values = listOf(s.name,s.code.orEmpty(),s.plantPart,s.notes)
                    val labels = listOf(Res.string.catalogue_name_field,Res.string.catalogue_code_field,Res.string.catalogue_part_field,Res.string.catalogue_notes_field)
                    items(values.indices.toList(),key = { "symptom-field:$it" },contentType = { if (it < 3) "single-field" else "multiline-field" }) { i ->
                        OutlinedTextField(values[i],onValueChange = { text -> activity(); vm.symptomField(i,text) },enabled = !state.busy,
                            singleLine = i < 3,label = { Text(stringResource(labels[i])) },modifier = Modifier.fillMaxWidth())
                    }
                    item(key = "symptom-form:stage",contentType = "symptom-form:stage") {
                        var expanded by remember { mutableStateOf(false) }
                        Text(stringResource(Res.string.catalogue_stage_field))
                        Box {
                            OutlinedButton(onClick = userAction { expanded = true },enabled = !state.busy) { Text(localizedStage(s.phenologicalStage)) }
                            DropdownMenu(expanded,onDismissRequest = { expanded = false }) {
                                PhenologicalStage.entries.forEach { stage -> DropdownMenuItem(text = { Text(localizedStage(stage)) },
                                    onClick = userAction { vm.stage(stage); expanded = false }) }
                            }
                        }
                    }
                    item(key = "symptom-form:actions",contentType = "form:actions") { FormActions(!state.busy,vm::save,vm::requestDiscard) }
                }
                null -> state.catalogue?.let { data ->
                    item(key = "manager:help",contentType = "manager:help") { InfoHelp(title = stringResource(Res.string.catalogue_manage),text = stringResource(Res.string.catalogue_manage_help)) }
                    item(key = "manager:add",contentType = "manager:add") {
                        Column {
                            Button(onClick = userAction(vm::newDisease),enabled = !state.busy) { Text(stringResource(Res.string.catalogue_add_disease)) }
                            Button(onClick = userAction(vm::newSymptom),enabled = !state.busy) { Text(stringResource(Res.string.catalogue_add_symptom)) }
                        }
                    }
                    if (data.legacy.hasEntries) item(key = "manager:legacy",contentType = "manager:legacy") {
                        OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(Res.string.catalogue_legacy_heading),style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(Res.string.catalogue_legacy_counts,data.legacy.diseases,data.legacy.symptoms))
                            Text(stringResource(Res.string.backup_catalogue_ownership))
                            InfoHelp(title = stringResource(Res.string.catalogue_legacy_heading),text = stringResource(Res.string.catalogue_legacy_help))
                            if (data.legacy.canAssign) Button(onClick = userAction(vm::requestLegacyAssignment),enabled = !state.busy) {
                                Text(stringResource(Res.string.catalogue_legacy_assign))
                            } else Text(stringResource(Res.string.catalogue_legacy_multiple))
                        } }
                    }
                    item(key = "manager:disease-heading",contentType = "manager:heading") { Text(stringResource(Res.string.catalogue_diseases_heading),style = MaterialTheme.typography.titleLarge) }
                    items(data.diseases,key = { "manager:disease:${it.diseaseId}" },contentType = { "manager:disease" }) { d ->
                        OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(if (d.isPredefined) builtInDiseaseName(d.code,d.name) else d.name,style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(if (d.isPredefined) Res.string.catalogue_builtin_badge else Res.string.catalogue_custom_badge))
                            if (!d.isPredefined) {
                                Text(d.description)
                                Row {
                                    TextButton(onClick = userAction { vm.editDisease(d) },enabled = !state.busy) { Text(stringResource(Res.string.catalogue_edit_action)) }
                                    TextButton(onClick = userAction { vm.requestDelete(CatalogueChange.DeleteDisease(d)) },enabled = !state.busy) { Text(stringResource(Res.string.catalogue_delete_action)) }
                                }
                                TextButton(onClick = userAction { vm.links(if (state.linkDiseaseId == d.diseaseId) null else d.diseaseId) },enabled = !state.busy) {
                                    Text(stringResource(if (state.linkDiseaseId == d.diseaseId) Res.string.catalogue_close_links else Res.string.catalogue_links_action))
                                }
                            }
                        } }
                    }
                    val linking = data.diseases.firstOrNull { it.diseaseId == state.linkDiseaseId && !it.isPredefined }
                    if (linking != null) {
                        item(key = "manager:link-help",contentType = "manager:link-help") { InfoHelp(title = linking.name,text = stringResource(Res.string.catalogue_links_help)) }
                        items(data.symptoms,key = { "manager:link:${linking.diseaseId}:${it.symptomId}" },contentType = { "manager:link" }) { s ->
                            val checked = CatalogueLink(linking.diseaseId,s.symptomId) in data.links
                            Row(Modifier.fillMaxWidth().toggleable(value = checked,enabled = !state.busy,role = Role.Checkbox,
                                onValueChange = { value -> activity(); vm.link(linking,s,value) })) {
                                Checkbox(checked = checked,onCheckedChange = null,enabled = !state.busy)
                                Text(symptomName(s),Modifier.padding(top = 12.dp))
                            }
                        }
                    }
                    item(key = "manager:symptom-heading",contentType = "manager:heading") { Text(stringResource(Res.string.catalogue_symptoms_heading),style = MaterialTheme.typography.titleLarge) }
                    if (data.symptoms.isEmpty()) item(key = "manager:empty",contentType = "manager:empty") { Text(stringResource(Res.string.catalogue_empty)) }
                    items(data.symptoms,key = { "manager:symptom:${it.symptomId}" },contentType = { "manager:symptom" }) { s ->
                        OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(symptomName(s),style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(if (s.isPredefined) Res.string.catalogue_builtin_badge else Res.string.catalogue_custom_badge))
                            Text(symptomPart(s)); Text(localizedStage(s.phenologicalStage)); Text(s.notes)
                            if (!s.isPredefined) Row {
                                TextButton(onClick = userAction { vm.editSymptom(s) },enabled = !state.busy) { Text(stringResource(Res.string.catalogue_edit_action)) }
                                TextButton(onClick = userAction { vm.requestDelete(CatalogueChange.DeleteSymptom(s)) },enabled = !state.busy) { Text(stringResource(Res.string.catalogue_delete_action)) }
                            }
                        } }
                    }
                }
            }
        }
    }
    if (state.legacyConfirmation != null) AlertDialog(onDismissRequest = vm::cancelDialog,
        text = {
            val preview = state.legacyConfirmation
            if (preview != null) LazyColumn(Modifier.heightIn(max = 400.dp),verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item(key = "review:help",contentType = "review:help") { Text(stringResource(Res.string.catalogue_legacy_confirmation)) }
                item(key = "review:diseases",contentType = "review:heading") { Text(stringResource(Res.string.catalogue_diseases_heading),style = MaterialTheme.typography.titleMedium) }
                items(preview.diseases,key = { "review:disease:${it.diseaseId}" },contentType = { "review:disease" }) { row ->
                    Column { Text(row.name); row.code?.let { Text(it) }; Text(row.description); Text(row.vectors); Text(row.factors); Text(row.treatmentSuggestion) }
                }
                item(key = "review:symptoms",contentType = "review:heading") { Text(stringResource(Res.string.catalogue_symptoms_heading),style = MaterialTheme.typography.titleMedium) }
                items(preview.symptoms,key = { "review:symptom:${it.symptomId}" },contentType = { "review:symptom" }) { row ->
                    Column { Text(row.name); row.code?.let { Text(it) }; Text(row.plantPart); Text(localizedStage(row.phenologicalStage)); Text(row.notes) }
                }
            }
        },
        confirmButton = { TextButton(onClick = userAction(vm::confirmLegacyAssignment),enabled = !state.busy) { Text(stringResource(Res.string.catalogue_confirm_action)) } },
        dismissButton = { TextButton(onClick = userAction(vm::cancelDialog),enabled = !state.busy) { Text(stringResource(Res.string.catalogue_cancel_action)) } })
    if (state.deletion != null || state.discard) AlertDialog(onDismissRequest = vm::cancelDialog,
        text = { Text(stringResource(if (state.discard) Res.string.catalogue_discard_confirmation else Res.string.catalogue_delete_confirmation)) },
        confirmButton = { TextButton(onClick = userAction { if (state.discard) vm.discard() else vm.confirmDelete() },enabled = !state.busy) { Text(stringResource(Res.string.catalogue_confirm_action)) } },
        dismissButton = { TextButton(onClick = userAction(vm::cancelDialog),enabled = !state.busy) { Text(stringResource(Res.string.catalogue_cancel_action)) } })
}
@Composable
private fun FormActions(enabled: Boolean,onSave: () -> Unit,onCancel: () -> Unit) {
    Row {
        Button(onClick = userAction(onSave),enabled = enabled) { Text(stringResource(Res.string.catalogue_save_action)) }
        TextButton(onClick = userAction(onCancel),enabled = enabled) { Text(stringResource(Res.string.catalogue_cancel_action)) }
    }
}
@Composable
private fun catalogueIssue(issue: CatalogueFailure): String = stringResource(when(issue) {
    CatalogueFailure.NameRequired -> Res.string.catalogue_issue_name
    CatalogueFailure.TooLong -> Res.string.catalogue_issue_length
    CatalogueFailure.ReservedCode -> Res.string.catalogue_issue_code
    CatalogueFailure.Protected -> Res.string.catalogue_issue_protected
    CatalogueFailure.Conflict -> Res.string.catalogue_issue_conflict
    CatalogueFailure.InUse -> Res.string.catalogue_issue_used
    CatalogueFailure.NotAllowed -> Res.string.catalogue_issue_access
    CatalogueFailure.Unavailable -> Res.string.catalogue_issue_unavailable
})

@Composable
private fun symptomName(value: SymptomDomainModel): String {
    val reference = ReferenceSymptom.entries.firstOrNull { it.code == value.code }
    return if (value.isPredefined && reference != null) referenceSymptomName(reference) else value.name
}

@Composable
private fun symptomPart(value: SymptomDomainModel): String {
    if (!value.isPredefined) return value.plantPart
    val reference = ReferenceSymptom.entries.firstOrNull { it.code == value.code } ?: return value.plantPart
    return stringResource(when(reference) {
        ReferenceSymptom.LEAF_OIL_SPOT -> Res.string.catalogue_downy_leaf_part
        ReferenceSymptom.DOWNY_LEAF_UNDERSIDE -> Res.string.catalogue_downy_underside_part
        ReferenceSymptom.POWDERY_LEAF_PATCH -> Res.string.catalogue_powdery_leaf_part
        ReferenceSymptom.POWDERY_CLUSTER_PATCH -> Res.string.catalogue_powdery_cluster_part
        ReferenceSymptom.GRAY_BERRY_GROWTH -> Res.string.catalogue_botrytis_berry_part
        ReferenceSymptom.BOTRYTIS_SHOOT_PATCH -> Res.string.catalogue_botrytis_shoot_part
    })
}
