
package com.rncoding.testvineshield.core.data.repository

import com.rncoding.testvineshield.core.data.local.database.daos.BlockDao
import com.rncoding.testvineshield.core.data.local.mappers.BlockMapper
import com.rncoding.testvineshield.core.domain.datamodels.BlockDomainModel
import com.rncoding.testvineshield.core.domain.repository.BlockRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.datetime.LocalDate
import com.rncoding.testvineshield.core.domain.datamodels.enums.PhenologicalStage
import com.rncoding.testvineshield.core.domain.datamodels.BlockStageObservation
import kotlinx.coroutines.flow.map

import androidx.room.RoomDatabase
import com.rncoding.testvineshield.core.data.disease_risk.alerts.*
import com.rncoding.testvineshield.core.domain.security.SessionManager
import com.rncoding.testvineshield.core.domain.time.AppClock
import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskEvaluationCoordinator
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.error.Result
import kotlinx.coroutines.CancellationException

class BlockRepositoryImpl internal constructor(
    private val blockDao: BlockDao,
    private val blockMapper: BlockMapper,
    private val contextWrites: BlockContextWrites
) : BlockRepository {
    constructor(blockDao: BlockDao, blockMapper: BlockMapper, database: RoomDatabase,
        sessions: SessionManager, clock: AppClock,
        evaluationCoordinator: DiseaseRiskEvaluationCoordinator = DiseaseRiskEvaluationCoordinator()
    ) : this(blockDao, blockMapper, RiskBlockContextWriter(RoomRiskSnapshotTransactions(database), sessions,
        clock, evaluationCoordinator) { _, block ->
        blockDao.updateBlockFields(
            vineyardId = block.vineyardId, blockId = block.blockId, name = block.name,
            area = block.area, vineVariety = block.vineVariety, color = block.color,
            rootStock = block.rootStock, rowCount = block.rowCount, rowSpacing = block.rowSpacing,
            plantedAt = block.plantedAt, phenologicalStage = block.phenologicalStage,
            areaUnit = block.areaUnit, rowSpacingUnit = block.rowSpacingUnit,
            stageObservedOn = block.stageObservedOn
        )
    })

    override fun observeStagesOn(
        ownerId: Long, vineyardId: Long, date: LocalDate
    ): Flow<Map<Long, PhenologicalStage>> =
        blockDao.observeStageObservations(ownerId, vineyardId, date)
            .map { rows -> rows.associate { it.blockId to it.stage } }

    override suspend fun getRecentStageObservations(
        ownerId: Long,
        vineyardId: Long,
        blockId: Long
    ): List<BlockStageObservation> =
        blockDao.getRecentStageObservations(ownerId, vineyardId, blockId)
            .map { BlockStageObservation(it.observedOn, it.stage) }


    override fun observeBlocks(
        vineyardId: Long
    ): Flow<List<BlockDomainModel>> {
        require(vineyardId > 0L) {
            "Vineyard ID must be positive."
        }

        return blockDao.observeBlocksForVineyard(vineyardId)
            .map { entities ->
                entities.map(blockMapper::toDomain)
            }
    }

    override suspend fun getBlock(
        vineyardId: Long,
        blockId: Long
    ): BlockDomainModel? {
        require(vineyardId > 0L)
        require(blockId > 0L)

        return blockDao.getBlockById(
            vineyardId = vineyardId,
            blockId = blockId
        )?.let(blockMapper::toDomain)
    }

    override suspend fun createBlock(
        block: BlockDomainModel
    ): Long? {
        require(block.blockId == 0L) {
            "A new block must have ID 0."
        }
        require(block.vineyardId > 0L)

        val id = blockDao.insertBlock(
            blockMapper.toEntity(block)
        )

        return id.takeIf { it > 0L }
    }

    override suspend fun updateBlock(block: BlockDomainModel): Result<Unit, AppError> {
        require(block.blockId > 0L && block.vineyardId > 0L)
        return try {
            if (contextWrites.update(block) == 1) Result.Success(Unit) else Result.Error(BlockError.NotFound)
        } catch (e: CancellationException) {
            throw e
        } catch (e: BlockContextAuthorityUnavailable) {
            Result.Error(AuthError.NoActiveSession)
        } catch (e: Exception) {
            Result.Error(DatabaseError.Unknown(DatabaseError.Operation.UPDATE, e))
        }
    }

    override suspend fun deleteBlock(
        vineyardId: Long,
        blockId: Long
    ): Boolean {
        require(vineyardId > 0L)
        require(blockId > 0L)

        return blockDao.deleteBlockById(
            vineyardId = vineyardId,
            blockId = blockId
        ) > 0
    }
}
