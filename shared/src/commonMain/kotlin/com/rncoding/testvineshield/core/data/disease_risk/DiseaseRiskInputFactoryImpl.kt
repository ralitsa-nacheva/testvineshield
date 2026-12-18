package com.rncoding.testvineshield.core.data.disease_risk

import com.rncoding.testvineshield.core.domain.disease_risk.*
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZone

class DiseaseRiskInputFactoryImpl(
    private val monitoringRepository: DiseaseRiskMonitoringConfigurationRepository,
    private val vineyardContextProvider: DiseaseRiskVineyardContextProvider,
    private val weatherWindowPolicy: DiseaseRiskWeatherWindowPolicy,
    private val weatherProvider: DiseaseRiskWeatherProvider,
    private val hostContextProvider: DiseaseRiskHostContextProvider
) : DiseaseRiskInputFactory {

    override suspend fun createInput(
        modelType: DiseaseRiskModelType,
        diseaseId: Long,
        vineyardId: Long,
        blockId: Long,
        calculatedAt: Long,
        previousState: DiseaseRiskModelState?
    ): DiseaseRiskInputResult {

        try {
            // 1. Retrieve monitoring configuration.
            val configuration = monitoringRepository.getConfiguration(
                vineyardId = vineyardId,
                blockId = blockId,
                diseaseId = diseaseId,
                modelType = modelType
            ) ?: return DiseaseRiskInputResult.MissingMonitoringConfiguration(
                vineyardId = vineyardId,
                blockId = blockId,
                diseaseId = diseaseId,
                modelType = modelType
            )

            if (!configuration.enabled) {
                return DiseaseRiskInputResult.MonitoringDisabled(
                    vineyardId = vineyardId,
                    blockId = blockId,
                    diseaseId = diseaseId,
                    modelType = modelType
                )
            }

            // The primary model requires classified soil wetness. The production
            // provider has no supported conversion from volumetric soil moisture.
            if (modelType == DiseaseRiskModelType.DOWNY_MILDEW_PRIMARY) {
                return DiseaseRiskInputResult.SoilWetnessEvidenceUnavailable
            }

            // 2. Retrieve vineyard time zone.
            val timeZoneString = vineyardContextProvider.getTimeZone(
                vineyardId = vineyardId
            ) ?: return DiseaseRiskInputResult.MissingVineyard(
                vineyardId = vineyardId
            )

            val timeZone = try {
                TimeZone.of(timeZoneString)
            } catch (_: IllegalArgumentException) {
                return DiseaseRiskInputResult.InvalidTimeZone(
                    timeZone = timeZoneString
                )
            }

            // 3. Calculate weather window.
            val window = weatherWindowPolicy.getWindow(
                modelType = modelType,
                calculatedAt = calculatedAt,
                timeZone = timeZoneString,
                monitoringStartDate = configuration.monitoringStartDate,
                previousState = previousState
            )

            if (window.startTimestamp >= window.endTimestamp) {
                return DiseaseRiskInputResult.NoNewWeather
            }

            kotlinx.coroutines.currentCoroutineContext()[com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskInputWindowTrace]?.record(window.startTimestamp,window.endTimestamp)

            // 4. Retrieve historical weather.
            val hourlyWeather = weatherProvider.getHistoricalWeather(
                vineyardId = vineyardId,
                startTimestamp = window.startTimestamp,
                endTimestamp = window.endTimestamp
            )

            val weatherValidationError =
                HourlyWeatherContinuityValidator.validateWindowCompleteness(
                    weather = hourlyWeather,
                    window = window
                )

            if (weatherValidationError != null) {
                return DiseaseRiskInputResult.InsufficientWeather(
                    reason = weatherValidationError
                )
            }

            // 5. Retrieve the dated observation for the requested local day.
            val stageDate = if (modelType == DiseaseRiskModelType.BOTRYTIS) {
                window.singleLocalDate(timeZone) ?: return DiseaseRiskInputResult.InsufficientStageEvidence
            } else null
            val hostContext = hostContextProvider.getHostContext(
                vineyardId = vineyardId,
                blockId = blockId,
                diseaseId = diseaseId,
                stageDate = stageDate
            )

            if (modelType == DiseaseRiskModelType.BOTRYTIS &&
                !hostContext.hasStageObservationFor(window, timeZone)
            ) {
                return DiseaseRiskInputResult.InsufficientStageEvidence
            }

            // 6. Construct the model input.
            val input = DiseaseRiskInput(
                diseaseId = diseaseId,
                vineyardId = vineyardId,
                blockId = blockId,
                timeZone = timeZoneString,
                hourlyWeather = hourlyWeather,
                dailyWeather = emptyList(),
                hostContext = hostContext,
                monitoringStartDate = configuration.monitoringStartDate
            )

            return DiseaseRiskInputResult.Success(input)

        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            return DiseaseRiskInputResult.Failure(
                reason = exception.message
                    ?: "Unable to construct disease-risk input."
            )
        }
    }
}