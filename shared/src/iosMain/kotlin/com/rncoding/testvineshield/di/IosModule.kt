package com.rncoding.testvineshield.di

import com.rncoding.testvineshield.core.data.local.database.DatabaseFactory
import com.rncoding.testvineshield.core.data.local.database.IosDatabaseFactory
import com.rncoding.testvineshield.core.data.local.database.VineshieldDatabase
import com.rncoding.testvineshield.core.data.local.database.VineshieldDatabaseProvider
import com.rncoding.testvineshield.core.data.local.database.createVineshieldDatabaseProvider
import com.rncoding.testvineshield.core.data.remote.HttpClientFactory
import com.rncoding.testvineshield.core.data.remote.IosHttpClientFactory
import com.rncoding.testvineshield.core.data.security.IosLocalAuthenticator
import com.rncoding.testvineshield.core.data.security.IosPasswordHasher
import com.rncoding.testvineshield.core.data.security.IosSecureStorage
import com.rncoding.testvineshield.core.domain.security.LocalAuthenticator
import com.rncoding.testvineshield.core.domain.security.PasswordHasher
import com.rncoding.testvineshield.core.domain.security.SecureStorage
import com.rncoding.testvineshield.core.data.scheduler.ForegroundWeatherHistoryRiskScheduler
import com.rncoding.testvineshield.core.domain.scheduler.WeatherHistoryRiskScheduler
import com.rncoding.testvineshield.core.domain.usecases.weather.ExecuteForegroundWeatherHistoryRiskUseCase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import io.ktor.client.HttpClient
import org.koin.dsl.module

val iosModule =
    module {

        /*
         * Database
         */

        single<DatabaseFactory> {
            IosDatabaseFactory()
        }

        single<VineshieldDatabaseProvider> {
            createVineshieldDatabaseProvider(get<DatabaseFactory>())
        }
        single<VineshieldDatabase> { get<VineshieldDatabaseProvider>().requireReady() }

        /*
         * Networking
         */

        single<HttpClientFactory> {
            IosHttpClientFactory()
        }

        single<HttpClient> {
            get<HttpClientFactory>().create()
        }

        /*
         * Security
         */

        single<PasswordHasher> {
            IosPasswordHasher()
        }

        single<SecureStorage> {
            IosSecureStorage()
        }

        single { IosLocalAuthenticator() }
        single<LocalAuthenticator> { get<IosLocalAuthenticator>() }
        single { ExecuteForegroundWeatherHistoryRiskUseCase(get(), get(), get()) }
        single {
            ForegroundWeatherHistoryRiskScheduler(
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
                // Resolve only when executing, avoiding a session-coordinator DI cycle.
                execute = { userId, vineyardId ->
                    get<ExecuteForegroundWeatherHistoryRiskUseCase>()(userId, vineyardId)
                }
            )
        }
        single<WeatherHistoryRiskScheduler> { get<ForegroundWeatherHistoryRiskScheduler>() }
        single<com.rncoding.testvineshield.core.domain.backup.BackupCipher> {
            com.rncoding.testvineshield.core.data.backup.crypto.IosBackupCipher()
        }
    }
