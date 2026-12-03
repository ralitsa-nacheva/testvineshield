package com.rncoding.testvineshield.core.data.local.database.daos

import androidx.room.*
import com.rncoding.testvineshield.core.data.local.database.entities.*
import com.rncoding.testvineshield.core.domain.datamodels.enums.PhenologicalStage
import kotlinx.coroutines.flow.Flow

@Dao
interface WorkspaceCatalogueDao {
    @Query("SELECT workspace_id FROM workspace WHERE owner_user_id = :ownerId")
    suspend fun workspaceForOwner(ownerId: Long): Long?

    @Query("""
        SELECT * FROM disease WHERE is_predefined = 1 OR workspace_id IN
        (SELECT workspace_id FROM workspace WHERE owner_user_id = :ownerId)
        ORDER BY name, disease_id
    """)
    fun observeDiseases(ownerId: Long): Flow<List<DiseaseEntity>>

    @Query("""
        SELECT * FROM symptom WHERE is_predefined = 1 OR workspace_id IN
        (SELECT workspace_id FROM workspace WHERE owner_user_id = :ownerId)
        ORDER BY name, symptom_id
    """)
    fun observeSymptoms(ownerId: Long): Flow<List<SymptomEntity>>

    @Query("""
        SELECT * FROM disease WHERE disease_id = :id AND (is_predefined = 1 OR workspace_id IN
        (SELECT workspace_id FROM workspace WHERE owner_user_id = :ownerId))
    """)
    suspend fun getDisease(ownerId: Long, id: Long): DiseaseEntity?

    @Insert suspend fun insertDisease(value: DiseaseEntity): Long
    @Insert suspend fun insertSymptom(value: SymptomEntity): Long

    @Query("""
        UPDATE disease SET code = :code, name = :name, description = :description, vectors = :vectors,
        factors = :factors, treatment_suggestion = :treatment
        WHERE disease_id = :id AND is_predefined = 0 AND workspace_id IN
        (SELECT workspace_id FROM workspace WHERE owner_user_id = :ownerId)
    """)
    suspend fun updateDisease(ownerId: Long, id: Long, code: String?, name: String, description: String,
        vectors: String, factors: String, treatment: String): Int

    @Query("""
        SELECT EXISTS(SELECT 1 FROM disease_occurrence WHERE disease_id = :id)
        OR EXISTS(SELECT 1 FROM disease_alert WHERE disease_id = :id)
        OR EXISTS(SELECT 1 FROM disease_risk_monitoring_configuration WHERE disease_id = :id)
        OR EXISTS(SELECT 1 FROM disease_risk_evaluation WHERE disease_id = :id)
        OR EXISTS(SELECT 1 FROM disease_risk_model_state WHERE disease_id = :id)
        OR EXISTS(SELECT 1 FROM disease_symptom_cross_ref WHERE disease_id = :id)
    """)
    suspend fun isDiseaseReferenced(id: Long): Boolean

    @Query("""
        DELETE FROM disease WHERE disease_id = :id AND is_predefined = 0 AND workspace_id IN
        (SELECT workspace_id FROM workspace WHERE owner_user_id = :ownerId)
        AND NOT EXISTS(SELECT 1 FROM disease_occurrence WHERE disease_id = :id)
        AND NOT EXISTS(SELECT 1 FROM disease_alert WHERE disease_id = :id)
        AND NOT EXISTS(SELECT 1 FROM disease_risk_monitoring_configuration WHERE disease_id = :id)
        AND NOT EXISTS(SELECT 1 FROM disease_risk_evaluation WHERE disease_id = :id)
        AND NOT EXISTS(SELECT 1 FROM disease_risk_model_state WHERE disease_id = :id)
        AND NOT EXISTS(SELECT 1 FROM disease_symptom_cross_ref WHERE disease_id = :id)
    """)
    suspend fun deleteDisease(ownerId: Long, id: Long): Int

    @Query("""
        UPDATE symptom SET code = :code, name = :name, plant_part = :part, phenological_stage = :stage, notes = :notes
        WHERE symptom_id = :id AND is_predefined = 0 AND workspace_id IN
        (SELECT workspace_id FROM workspace WHERE owner_user_id = :ownerId)
    """)
    suspend fun updateSymptom(ownerId: Long, id: Long, code: String?, name: String, part: String,
        stage: PhenologicalStage, notes: String): Int

    @Query("""
        DELETE FROM symptom WHERE symptom_id = :id AND is_predefined = 0 AND workspace_id IN
        (SELECT workspace_id FROM workspace WHERE owner_user_id = :ownerId)
        AND NOT EXISTS(SELECT 1 FROM observed_symptom WHERE symptom_id = :id)
        AND NOT EXISTS(SELECT 1 FROM occurrence_symptom_cross_ref WHERE symptom_id = :id)
        AND NOT EXISTS(SELECT 1 FROM disease_symptom_cross_ref WHERE symptom_id = :id)
    """)
    suspend fun deleteSymptom(ownerId: Long, id: Long): Int

    @Query("""
        SELECT * FROM symptom WHERE symptom_id = :id AND (is_predefined = 1 OR workspace_id IN
        (SELECT workspace_id FROM workspace WHERE owner_user_id = :ownerId))
    """)
    suspend fun getSymptom(ownerId: Long, id: Long): SymptomEntity?

    @Query("""
        SELECT t.disease_id AS diseaseId, t.symptom_id AS symptomId FROM disease_symptom_cross_ref t
        JOIN disease d ON d.disease_id = t.disease_id JOIN symptom s ON s.symptom_id = t.symptom_id
        WHERE (d.is_predefined = 1 OR d.workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id = :ownerId))
          AND (s.is_predefined = 1 OR s.workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id = :ownerId))
        ORDER BY t.disease_id, t.symptom_id
    """)
    fun observeLinks(ownerId: Long): Flow<List<com.rncoding.testvineshield.core.domain.datamodels.CatalogueLink>>

    @Query("""
        SELECT (SELECT count(*) FROM disease WHERE is_predefined = 0 AND workspace_id IS NULL) AS diseases,
               (SELECT count(*) FROM symptom WHERE is_predefined = 0 AND workspace_id IS NULL) AS symptoms,
               (SELECT count(*) FROM user) AS localAccounts,
               (SELECT count(*) FROM workspace) AS localWorkspaces
    """)
    fun observeLegacySummary(): Flow<com.rncoding.testvineshield.core.domain.datamodels.LegacyCatalogueSummary>

    @Query("SELECT EXISTS(SELECT 1 FROM disease_symptom_cross_ref WHERE disease_id = :diseaseId AND symptom_id = :symptomId)")
    suspend fun hasLink(diseaseId: Long, symptomId: Long): Boolean

    @Query("""
        INSERT INTO disease_symptom_cross_ref(disease_id,symptom_id)
        SELECT d.disease_id,s.symptom_id FROM disease d JOIN symptom s ON s.symptom_id = :symptomId
        WHERE d.disease_id = :diseaseId AND d.is_predefined = 0
          AND d.workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id = :ownerId)
          AND (s.is_predefined = 1 OR s.workspace_id = d.workspace_id)
    """)
    suspend fun insertOwnedLink(ownerId: Long, diseaseId: Long, symptomId: Long): Long

    @Query("""
        DELETE FROM disease_symptom_cross_ref WHERE disease_id = :diseaseId AND symptom_id = :symptomId
          AND disease_id IN (SELECT disease_id FROM disease WHERE is_predefined = 0 AND workspace_id IN
          (SELECT workspace_id FROM workspace WHERE owner_user_id = :ownerId))
          AND symptom_id IN (SELECT symptom_id FROM symptom WHERE is_predefined = 1 OR workspace_id IN
          (SELECT workspace_id FROM workspace WHERE owner_user_id = :ownerId))
    """)
    suspend fun deleteOwnedLink(ownerId: Long, diseaseId: Long, symptomId: Long): Int

    @Query("""
        SELECT (SELECT count(*) FROM disease WHERE is_predefined = 0 AND workspace_id IS NULL) AS diseases,
               (SELECT count(*) FROM symptom WHERE is_predefined = 0 AND workspace_id IS NULL) AS symptoms,
               (SELECT count(*) FROM user) AS localAccounts,
               (SELECT count(*) FROM workspace) AS localWorkspaces
    """)
    suspend fun legacySummary(): com.rncoding.testvineshield.core.domain.datamodels.LegacyCatalogueSummary

    @Query("""
        UPDATE disease SET workspace_id = :workspaceId WHERE workspace_id IS NULL AND is_predefined = 0
          AND (SELECT count(*) FROM user) = 1 AND (SELECT count(*) FROM workspace) = 1
          AND EXISTS(SELECT 1 FROM workspace WHERE workspace_id = :workspaceId AND owner_user_id = :ownerId)
    """)
    suspend fun assignLegacyDiseases(ownerId: Long, workspaceId: Long): Int

    @Query("""
        UPDATE symptom SET workspace_id = :workspaceId WHERE workspace_id IS NULL AND is_predefined = 0
          AND (SELECT count(*) FROM user) = 1 AND (SELECT count(*) FROM workspace) = 1
          AND EXISTS(SELECT 1 FROM workspace WHERE workspace_id = :workspaceId AND owner_user_id = :ownerId)
    """)
    suspend fun assignLegacySymptoms(ownerId: Long, workspaceId: Long): Int

    @Query("SELECT * FROM disease WHERE is_predefined = 0 AND workspace_id IS NULL ORDER BY disease_id")
    suspend fun legacyDiseases(): List<DiseaseEntity>
    @Query("SELECT * FROM symptom WHERE is_predefined = 0 AND workspace_id IS NULL ORDER BY symptom_id")
    suspend fun legacySymptoms(): List<SymptomEntity>
}
