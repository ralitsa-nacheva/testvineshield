package com.rncoding.testvineshield.core.data.repository
import com.rncoding.testvineshield.core.data.disease_risk.alerts.*
import com.rncoding.testvineshield.core.data.local.database.daos.*
import com.rncoding.testvineshield.core.data.local.database.entities.WeatherHistoryEntity
/** Test-only orchestration adapter. Real session/SQLite boundaries are tested separately. */
internal class HostWeatherHistoryWriteAccess(private val dao:WeatherCacheDao):WeatherHistoryWriteAccess {
 override suspend fun begin(vineyard:Long,latitude:Double,longitude:Double,zone:String):PreparedWeatherHistoryWrite? =
  dao.begin(vineyard,latitude,longitude,zone,"history",kotlin.time.Clock.System.now().toEpochMilliseconds())?.let {row ->object:PreparedWeatherHistoryWrite(){override val request=row}}
 override suspend fun complete(prepared:PreparedWeatherHistoryWrite,rows:List<WeatherHistoryEntity>,fetchedAt:Long)=dao.completeHistoryPreservingGenerated(prepared.request,rows,fetchedAt)
 override suspend fun fail(prepared:PreparedWeatherHistoryWrite,code:String)=dao.fail(prepared.request,code)
}
