
package com.rncoding.testvineshield.core.data.repository

import com.rncoding.testvineshield.core.data.datasource.WeatherRemoteDataSource
import com.rncoding.testvineshield.core.data.local.database.daos.VineyardDao
import com.rncoding.testvineshield.core.data.local.database.daos.WeatherHistoryDao
import com.rncoding.testvineshield.core.data.local.database.daos.WeatherCacheDao
import com.rncoding.testvineshield.core.data.local.database.daos.WeatherCacheRequest
import com.rncoding.testvineshield.core.data.local.database.entities.WeatherHistoryEntity
import com.rncoding.testvineshield.core.data.local.mappers.WeatherHistoryMapper
import com.rncoding.testvineshield.core.data.remote.dto.WeatherDto
import com.rncoding.testvineshield.core.domain.error.Result
import com.rncoding.testvineshield.core.domain.error.WeatherHistoryError
import com.rncoding.testvineshield.core.domain.error.DatabaseError
import com.rncoding.testvineshield.core.domain.error.NetworkError


import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class WeatherHistoryRepositoryImplHostTest {

    private val vineyardDao = mockk<VineyardDao>()
    private val weatherHistoryDao = mockk<WeatherHistoryDao>()
    private val remoteDataSource = mockk<WeatherRemoteDataSource>()
    private val mapper = mockk<WeatherHistoryMapper>()

    private val store = mockk<WeatherCacheDao>(relaxed=true)

    private val repository = WeatherHistoryRepositoryImpl(
        remoteDataSource = remoteDataSource,
        vineyardDao = vineyardDao,
        cacheDao = store,
        weatherHistoryMapper = mapper, writes = HostWeatherHistoryWriteAccess(store),
        clock = com.rncoding.testvineshield.core.data.time.SystemAppClock()
    )

    private val vineyardId = 10L
    private val latitude = 42.7
    private val longitude = 23.3
    private val timeZone = "Europe/Sofia"

    private fun stubTimeZone() {
        coEvery { store.completeHistoryPreservingGenerated(any(),any(),any()) } returns 0
        coEvery { store.begin(vineyardId,latitude,longitude,timeZone,"history",any()) } returns
            WeatherCacheRequest(vineyardId,1,"generation","token","history",latitude,longitude,timeZone,1)
        coEvery {
            vineyardDao.getVineyardTimeZone(vineyardId)
        } returns timeZone
    }

    private fun weatherResponse(): WeatherDto {
        val response = mockk<WeatherDto>()
        every { response.timezone } returns timeZone
        return response
    }

    private fun stubRemote(response: WeatherDto) {
        coEvery {
            remoteDataSource.fetchWeather(
                latitude = latitude,
                longitude = longitude,
                timeZone = timeZone
            )
        } returns response
    }

    private fun stubMapping(
        response: WeatherDto,
        entities: List<WeatherHistoryEntity>
    ) {
        every {
            mapper.weatherDtoToEntity(
                weatherDto = response,
                vineyardId = vineyardId,
                latestCompletedHourStart = any()
            )
        } returns entities
    }

    @Test
    fun invalidVineyardIdIsRejectedBeforeAnyIO(): Unit = runBlocking {
        val result = repository.refreshWeatherHistory(
            vineyardId = 0L,
            latitude = latitude,
            longitude = longitude
        )

        val error = assertIs<Result.Error<*>>(result)
        assertIs<WeatherHistoryError.InvalidInput>(error.error)

        coVerify(exactly = 0) {
            vineyardDao.getVineyardTimeZone(any())
        }
        coVerify(exactly = 0) {
            remoteDataSource.fetchWeather(any(), any(), any())
        }
    }

    @Test
    fun invalidLatitudeIsRejected(): Unit = runBlocking {
        val result = repository.refreshWeatherHistory(
            vineyardId = vineyardId,
            latitude = 91.0,
            longitude = longitude
        )

        val error = assertIs<Result.Error<*>>(result)
        assertIs<WeatherHistoryError.InvalidInput>(error.error)

        coVerify(exactly = 0) {
            remoteDataSource.fetchWeather(any(), any(), any())
        }
    }

    @Test
    fun invalidLongitudeIsRejected(): Unit = runBlocking {
        val result = repository.refreshWeatherHistory(
            vineyardId = vineyardId,
            latitude = latitude,
            longitude = 181.0
        )

        val error = assertIs<Result.Error<*>>(result)
        assertIs<WeatherHistoryError.InvalidInput>(error.error)

        coVerify(exactly = 0) {
            remoteDataSource.fetchWeather(any(), any(), any())
        }
    }

    @Test
    fun cancellationDuringTimeZoneLookupIsPropagated(): Unit = runBlocking {
        coEvery {
            vineyardDao.getVineyardTimeZone(vineyardId)
        } throws CancellationException("Database read cancelled")

        assertFailsWith<CancellationException> {
            repository.refreshWeatherHistory(
                vineyardId, latitude, longitude
            )
        }

        coVerify(exactly = 0) {
            remoteDataSource.fetchWeather(any(), any(), any())
        }
    }

    @Test
    fun cancellationDuringRemoteFetchIsPropagated(): Unit = runBlocking {
        stubTimeZone()

        coEvery {
            remoteDataSource.fetchWeather(
                latitude, longitude, timeZone
            )
        } throws CancellationException("Network request cancelled")

        assertFailsWith<CancellationException> {
            repository.refreshWeatherHistory(
                vineyardId, latitude, longitude
            )
        }

        verify(exactly = 0) {
            mapper.weatherDtoToEntity(any(), any(), any())
        }
    }

    @Test
    fun timeZoneMismatchReturnsError(): Unit = runBlocking {
        stubTimeZone()

        val response = mockk<WeatherDto>()
        every { response.timezone } returns "UTC"

        stubRemote(response)

        val result = repository.refreshWeatherHistory(
            vineyardId, latitude, longitude
        )

        val error = assertIs<Result.Error<*>>(result)
        val mismatch =
            assertIs<WeatherHistoryError.TimeZoneMismatch>(error.error)

        assertEquals(timeZone, mismatch.expected)
        assertEquals("UTC", mismatch.actual)

        verify(exactly = 0) {
            mapper.weatherDtoToEntity(any(), any(), any())
        }
    }

    @Test
    fun emptyMappedWeatherSkipsDatabaseInsertion(): Unit = runBlocking {
        stubTimeZone()

        val response = weatherResponse()
        stubRemote(response)
        stubMapping(response, emptyList())

        val result = repository.refreshWeatherHistory(
            vineyardId, latitude, longitude
        )

        val success = assertIs<Result.Success<*>>(result)
        val refresh = assertIs<
                com.rncoding.testvineshield.core.domain.datamodels.WeatherHistoryRefreshResult
                >(success.data)

        assertEquals(vineyardId, refresh.vineyardId)
        assertEquals(0, refresh.receivedCompletedHours)
        assertEquals(0, refresh.insertedHours)
        assertEquals(0, refresh.ignoredHours)
        assertFalse(refresh.hasNewWeather)

        coVerify(exactly = 0) {
            weatherHistoryDao.insertMissingWeather(any())
        }
    }

    @Test
    fun insertedAndIgnoredHoursAreCountedCorrectly(): Unit = runBlocking {
        stubTimeZone()

        val response = weatherResponse()
        stubRemote(response)

        val first = mockk<WeatherHistoryEntity>()
        val second = mockk<WeatherHistoryEntity>()
        val third = mockk<WeatherHistoryEntity>()

        val entities = listOf(first, second, third)

        stubMapping(response, entities)

        coEvery {
            store.completeHistoryPreservingGenerated(any(),entities,any())
        } returns 2

        val result = repository.refreshWeatherHistory(
            vineyardId, latitude, longitude
        )

        val success = assertIs<Result.Success<*>>(result)
        val refresh = assertIs<
                com.rncoding.testvineshield.core.domain.datamodels.WeatherHistoryRefreshResult
                >(success.data)

        assertEquals(3, refresh.receivedCompletedHours)
        assertEquals(2, refresh.insertedHours)
        assertEquals(1, refresh.ignoredHours)
        assertTrue(refresh.hasNewWeather)

        coVerify(exactly = 1) {
            store.completeHistoryPreservingGenerated(any(),entities,any())
        }
    }

    @Test
    fun cancellationDuringDatabaseInsertionIsPropagated(): Unit = runBlocking {
        stubTimeZone()

        val response = weatherResponse()
        stubRemote(response)

        val entity = mockk<WeatherHistoryEntity>()
        val entities = listOf(entity)

        stubMapping(response, entities)

        coEvery {
            store.completeHistoryPreservingGenerated(any(),entities,any())
        } throws CancellationException("Insert cancelled")

        assertFailsWith<CancellationException> {
            repository.refreshWeatherHistory(
                vineyardId, latitude, longitude
            )
        }
    }


    @Test
    fun missingVineyardReturnsNotFound(): Unit = runBlocking {
        coEvery {
            vineyardDao.getVineyardTimeZone(vineyardId)
        } returns null

        val result = repository.refreshWeatherHistory(
            vineyardId, latitude, longitude
        )

        val error = assertIs<Result.Error<*>>(result)
        assertIs<DatabaseError.NotFound>(error.error)

        coVerify(exactly = 0) {
            remoteDataSource.fetchWeather(any(), any(), any())
        }
    }

    @Test
    fun timezoneDatabaseFailureReturnsReadError(): Unit = runBlocking {
        coEvery {
            vineyardDao.getVineyardTimeZone(vineyardId)
        } throws IllegalStateException("Database unavailable")

        val result = repository.refreshWeatherHistory(
            vineyardId, latitude, longitude
        )

        val error = assertIs<Result.Error<*>>(result)
        val databaseError =
            assertIs<DatabaseError.Unknown>(error.error)

        assertEquals(
            DatabaseError.Operation.READ,
            databaseError.operation
        )

        coVerify(exactly = 0) {
            remoteDataSource.fetchWeather(any(), any(), any())
        }
    }

    @Test
    fun networkFailureReturnsMappedNetworkError(): Unit = runBlocking {
        stubTimeZone()

        coEvery {
            remoteDataSource.fetchWeather(
                latitude, longitude, timeZone
            )
        } throws IllegalStateException("Unexpected network failure")

        val result = repository.refreshWeatherHistory(
            vineyardId, latitude, longitude
        )

        val error = assertIs<Result.Error<*>>(result)
        assertIs<NetworkError.Unknown>(error.error)

        verify(exactly = 0) {
            mapper.weatherDtoToEntity(any(), any(), any())
        }
    }

    @Test
    fun mappingFailureReturnsSerializationError(): Unit = runBlocking {
        stubTimeZone()

        val response = weatherResponse()
        stubRemote(response)

        every {
            mapper.weatherDtoToEntity(
                weatherDto = response,
                vineyardId = vineyardId,
                latestCompletedHourStart = any()
            )
        } throws IllegalArgumentException("Malformed hourly weather")

        val result = repository.refreshWeatherHistory(
            vineyardId, latitude, longitude
        )

        val error = assertIs<Result.Error<*>>(result)

        assertIs<NetworkError.SerializationError>(error.error)

        coVerify(exactly = 0) {
            weatherHistoryDao.insertMissingWeather(any())
        }
    }

    @Test
    fun insertionFailureReturnsDatabaseInsertError(): Unit = runBlocking {
        stubTimeZone()

        val response = weatherResponse()
        stubRemote(response)

        val entity = mockk<WeatherHistoryEntity>()
        val entities = listOf(entity)

        stubMapping(response, entities)

        coEvery {
            store.completeHistoryPreservingGenerated(any(),entities,any())
        } throws IllegalStateException("Database unavailable")

        val result = repository.refreshWeatherHistory(
            vineyardId, latitude, longitude
        )

        val error = assertIs<Result.Error<*>>(result)
        val databaseError =
            assertIs<DatabaseError.Unknown>(error.error)

        assertEquals(
            DatabaseError.Operation.INSERT,
            databaseError.operation
        )
    }

    @Test
    fun nonFiniteLatitudeIsRejected(): Unit = runBlocking {
        for (invalidLatitude in listOf(
            Double.NaN,
            Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY
        )) {
            val result = repository.refreshWeatherHistory(
                vineyardId = vineyardId,
                latitude = invalidLatitude,
                longitude = longitude
            )

            val error = assertIs<Result.Error<*>>(result)
            assertIs<WeatherHistoryError.InvalidInput>(error.error)
        }

        coVerify(exactly = 0) {
            vineyardDao.getVineyardTimeZone(any())
        }
    }

    @Test
    fun nonFiniteLongitudeIsRejected(): Unit = runBlocking {
        for (invalidLongitude in listOf(
            Double.NaN,
            Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY
        )) {
            val result = repository.refreshWeatherHistory(
                vineyardId = vineyardId,
                latitude = latitude,
                longitude = invalidLongitude
            )

            val error = assertIs<Result.Error<*>>(result)
            assertIs<WeatherHistoryError.InvalidInput>(error.error)
        }

        coVerify(exactly = 0) {
            vineyardDao.getVineyardTimeZone(any())
        }
    }



    @Test
    fun cancellationAfterTimezoneLookupPreventsRemoteFetch(): Unit = runBlocking {
        val childJob = CompletableDeferred<Job>()

        coEvery {
            vineyardDao.getVineyardTimeZone(vineyardId)
        } coAnswers {
            childJob.await().cancel(
                CancellationException("Cancelled after timezone lookup")
            )
            timeZone
        }

        val deferred = async {
            childJob.complete(
                currentCoroutineContext().job
            )

            repository.refreshWeatherHistory(
                vineyardId = vineyardId,
                latitude = latitude,
                longitude = longitude
            )
        }

        assertFailsWith<CancellationException> {
            deferred.await()
        }

        coVerify(exactly = 1) {
            vineyardDao.getVineyardTimeZone(vineyardId)
        }

        coVerify(exactly = 0) {
            remoteDataSource.fetchWeather(any(), any(), any())
        }
    }

    @Test fun missingOriginalAuthorityStopsBeforeNetwork()=runBlocking {
        stubTimeZone()
        val access=mockk<com.rncoding.testvineshield.core.data.disease_risk.alerts.WeatherHistoryWriteAccess>()
        coEvery {access.begin(any(),any(),any(),any())} throws com.rncoding.testvineshield.core.data.disease_risk.alerts.WeatherHistoryAuthorityUnavailable()
        val subject=WeatherHistoryRepositoryImpl(remoteDataSource,vineyardDao,mapper,store,access,com.rncoding.testvineshield.core.data.time.SystemAppClock())
        val error=assertIs<Result.Error<*>>(subject.refreshWeatherHistory(vineyardId,latitude,longitude)).error
        assertEquals(com.rncoding.testvineshield.core.domain.error.AuthError.NoActiveSession,error)
        coVerify(exactly=0){remoteDataSource.fetchWeather(any(),any(),any())}
    }
    @Test fun deniedCompletionAndCleanupRetainTypedAuthorityError()=runBlocking {
        stubTimeZone();val response=weatherResponse();stubRemote(response);stubMapping(response,emptyList())
        val access=mockk<com.rncoding.testvineshield.core.data.disease_risk.alerts.WeatherHistoryWriteAccess>()
        val ticket=object:com.rncoding.testvineshield.core.data.disease_risk.alerts.PreparedWeatherHistoryWrite(){override val request=WeatherCacheRequest(vineyardId,1,"generation","token","history",latitude,longitude,timeZone,1)}
        coEvery {access.begin(any(),any(),any(),any())} returns ticket
        coEvery {access.complete(ticket,any(),any())} throws com.rncoding.testvineshield.core.data.disease_risk.alerts.WeatherHistoryAuthorityUnavailable()
        coEvery {access.fail(ticket,any())} throws com.rncoding.testvineshield.core.data.disease_risk.alerts.WeatherHistoryAuthorityUnavailable()
        val subject=WeatherHistoryRepositoryImpl(remoteDataSource,vineyardDao,mapper,store,access,com.rncoding.testvineshield.core.data.time.SystemAppClock())
        assertEquals(com.rncoding.testvineshield.core.domain.error.AuthError.NoActiveSession,assertIs<Result.Error<*>>(subject.refreshWeatherHistory(vineyardId,latitude,longitude)).error)
        coVerify(exactly=1){access.complete(ticket,any(),any())}
        coVerify(exactly=1){access.fail(ticket,any())}
    }

}
