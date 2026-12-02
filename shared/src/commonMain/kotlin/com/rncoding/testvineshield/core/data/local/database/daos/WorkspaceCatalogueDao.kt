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
}
