package com.rncoding.testvineshield.core.domain.datamodels

/** No ownerless entry contents are disclosed by this summary. */
data class LegacyCatalogueSummary(val diseases: Int, val symptoms: Int, val localAccounts: Int, val localWorkspaces: Int = localAccounts) {
    val canAssign get() = localAccounts == 1 && localWorkspaces == 1
    val hasEntries get() = diseases > 0 || symptoms > 0
}
data class CatalogueLink(val diseaseId: Long, val symptomId: Long)
data class WorkspaceCatalogue(
    val diseases: List<DiseaseDomainModel>, val symptoms: List<SymptomDomainModel>,
    val links: List<CatalogueLink>, val legacy: LegacyCatalogueSummary
)
data class LegacyCataloguePreview(val summary: LegacyCatalogueSummary,
    val diseases: List<DiseaseDomainModel>, val symptoms: List<SymptomDomainModel>)
sealed interface CatalogueChange {
    data class AssignLegacy(val expected: LegacyCataloguePreview) : CatalogueChange
    data class SaveDisease(val value: DiseaseDomainModel, val expected: DiseaseDomainModel?) : CatalogueChange
    data class DeleteDisease(val expected: DiseaseDomainModel) : CatalogueChange
    data class SaveSymptom(val value: SymptomDomainModel, val expected: SymptomDomainModel?) : CatalogueChange
    data class DeleteSymptom(val expected: SymptomDomainModel) : CatalogueChange
    data class SetLink(val disease: DiseaseDomainModel, val symptom: SymptomDomainModel,
        val expectedLinked: Boolean, val linked: Boolean) : CatalogueChange
}
