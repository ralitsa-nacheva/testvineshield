package com.rncoding.testvineshield.core.data.repository

import com.rncoding.testvineshield.core.data.datasource.WeatherRemoteDataSource
import com.rncoding.testvineshield.core.data.local.database.daos.*
import com.rncoding.testvineshield.core.data.local.mappers.*
import com.rncoding.testvineshield.core.data.remote.WeatherNetworkErrorMapper
import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.error.Result
import com.rncoding.testvineshield.core.domain.repository.WeatherHistoryRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class WeatherHistoryRepositoryImpl internal constructor(
    private val remoteDataSource: WeatherRemoteDataSource,
    private val vineyardDao: VineyardDao,
    private val weatherHistoryMapper: WeatherHistoryMapper,
    private val cacheDao: WeatherCacheDao,
    private val writes:com.rncoding.testvineshield.core.data.disease_risk.alerts.WeatherHistoryWriteAccess,
    private val clock:com.rncoding.testvineshield.core.domain.time.AppClock,
    private val refreshCoordinator: WeatherRefreshCoordinator=WeatherRefreshCoordinator(),
    private val evaluationCoordinator: com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskEvaluationCoordinator=com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskEvaluationCoordinator()
) : WeatherHistoryRepository {
    constructor(remoteDataSource:WeatherRemoteDataSource,vineyardDao:VineyardDao,weatherHistoryMapper:WeatherHistoryMapper,cacheDao:WeatherCacheDao,
        database:androidx.room.RoomDatabase,sessions:com.rncoding.testvineshield.core.domain.security.SessionManager,clock:com.rncoding.testvineshield.core.domain.time.AppClock,
        refreshCoordinator:WeatherRefreshCoordinator=WeatherRefreshCoordinator(),evaluationCoordinator:com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskEvaluationCoordinator=com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskEvaluationCoordinator()):
        this(remoteDataSource,vineyardDao,weatherHistoryMapper,cacheDao,com.rncoding.testvineshield.core.data.disease_risk.alerts.RoomWeatherHistoryWriteAccess(database,cacheDao,sessions,clock),clock,refreshCoordinator,evaluationCoordinator)
    override suspend fun refreshWeatherHistory(vineyardId: Long,latitude: Double,longitude: Double): Result<WeatherHistoryRefreshResult,AppError> {
        if(vineyardId<=0 || !latitude.isFinite() || latitude !in -90.0..90.0 || !longitude.isFinite() || longitude !in -180.0..180.0)
            return Result.Error(WeatherHistoryError.InvalidInput("Invalid weather location"))
        return refreshCoordinator.withRefresh(vineyardId) {
            currentCoroutineContext().ensureActive()
            val zone=try { vineyardDao.getVineyardTimeZone(vineyardId) }
                catch(e: CancellationException) { throw e }
                catch(e: Exception) { return@withRefresh Result.Error(DatabaseErrorMapper.map(e,DatabaseError.Operation.READ)) }
                ?: return@withRefresh Result.Error(DatabaseError.NotFound("Vineyard"))
            currentCoroutineContext().ensureActive()
            val prepared=try { writes.begin(vineyardId,latitude,longitude,zone) }
                catch(e: CancellationException) { throw e }
                catch(e: com.rncoding.testvineshield.core.data.disease_risk.alerts.WeatherHistoryAuthorityUnavailable) { return@withRefresh Result.Error(AuthError.NoActiveSession) }
                catch(e: Exception) { return@withRefresh Result.Error(DatabaseErrorMapper.map(e,DatabaseError.Operation.READ)) }
                ?: return@withRefresh Result.Error(WeatherCacheSourceChanged)
            var finished=false
            try {
                val result=fetchAndCommit(prepared)
                if(result is Result.Error) recordWeatherHistoryFailure(writes,prepared,result.error)
                finished=true
                result
            } finally { if(!finished) recordWeatherHistoryFailure(writes,prepared,null) }
        }
    }
    private suspend fun fetchAndCommit(prepared:com.rncoding.testvineshield.core.data.disease_risk.alerts.PreparedWeatherHistoryWrite): Result<WeatherHistoryRefreshResult,AppError> {
        val request=prepared.request
        currentCoroutineContext().ensureActive()
        val response=try { remoteDataSource.fetchWeather(request.latitude,request.longitude,request.timeZone) }
            catch(e: CancellationException) { throw e }
            catch(e: Exception) { return Result.Error(WeatherNetworkErrorMapper.map(e)) }
        currentCoroutineContext().ensureActive()
        if(response.timezone!=request.timeZone) return Result.Error(WeatherHistoryError.TimeZoneMismatch(request.timeZone,response.timezone))
        val fetchedAt=clock.nowMillis()
        val rows=try { weatherHistoryMapper.weatherDtoToEntity(response,request.vineyardId,fetchedAt-3_600_000L) }
            catch(e: CancellationException) { throw e }
            catch(e: Exception) { return Result.Error(NetworkError.SerializationError(e)) }
        currentCoroutineContext().ensureActive()
        val inserted=try { evaluationCoordinator.withExclusiveEvaluation { writes.complete(prepared,rows,fetchedAt) } }
            catch(e: CancellationException) { throw e }
            catch(e: com.rncoding.testvineshield.core.data.disease_risk.alerts.WeatherHistoryAuthorityUnavailable) { return Result.Error(AuthError.NoActiveSession) }
            catch(e: Exception) { return Result.Error(DatabaseErrorMapper.map(e,DatabaseError.Operation.INSERT)) }
            ?: return Result.Error(WeatherCacheSourceChanged)
        currentCoroutineContext().ensureActive()
        return Result.Success(WeatherHistoryRefreshResult(request.vineyardId,fetchedAt,rows.size,inserted))
    }
    override fun observeLatestVineyardWeather(vineyardId: Long): Flow<WeatherHistoryDomainModel?> =
        cacheDao.observeLatestHistory(vineyardId).map { row -> row?.let(weatherHistoryMapper::entityToDomain) }
    override fun observeHistoricalVineyardWeather(vineyardId: Long,startTimestamp: Long): Flow<List<WeatherHistoryDomainModel>> =
        cacheDao.observeHistory(vineyardId,startTimestamp).map { rows -> rows.map(weatherHistoryMapper::entityToDomain) }
}
