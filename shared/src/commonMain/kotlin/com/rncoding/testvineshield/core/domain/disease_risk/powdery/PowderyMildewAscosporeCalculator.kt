package com.rncoding.testvineshield.core.domain.disease_risk.powdery

import com.rncoding.testvineshield.core.domain.disease_risk.ContinuousWetPeriodExtractor
import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskWeatherPoint
import com.rncoding.testvineshield.core.domain.disease_risk.HourlyWeatherContinuityValidator

class PowderyMildewAscosporeCalculator {

    fun evaluate(
        input: PowderyMildewAscosporeInput
    ): PowderyMildewAscosporeResult {

        if (input.weather.isEmpty()) {
            return emptyResult()
        }

        val weather =
            input.weather.sortedBy {
                it.timestamp
            }

        if (!HourlyWeatherContinuityValidator.isStrictlyContinuous(weather) || weather.any {
                !it.temperatureCelsius.isFinite() || it.precipitationMm == null ||
                    !it.precipitationMm.isFinite() || it.precipitationMm < 0.0
            }) return emptyResult()

        val precipitationMm =
            weather.sumOf {
                requireNotNull(it.precipitationMm)
            }

        if (!precipitationMm.isFinite()) return emptyResult()

        var accumulatedRain = 0.0
        val releaseIndex = weather.indexOfFirst { point ->
            accumulatedRain += requireNotNull(point.precipitationMm)
            accumulatedRain >= MIN_RELEASE_PRECIPITATION_MM &&
                point.temperatureCelsius > MIN_RELEASE_TEMPERATURE_C
        }

        val releaseConditionsMet = releaseIndex >= 0

        if (!releaseConditionsMet) {
            return PowderyMildewAscosporeResult(
                precipitationMm = precipitationMm,
                releaseConditionsMet = false,
                longestWetPeriodHours = null,
                wetPeriodMeanTemperatureCelsius = null,
                infectionConditionsMet = false
            )
        }

        // Pre-trigger wetness cannot establish infection after ascospore release.
        // The trigger row itself is not counted as a complete following wet hour.
        val postReleaseWeather = weather.drop(releaseIndex + 1)
        if (postReleaseWeather.isEmpty() ||
            postReleaseWeather.any {
                it.leafWetness?.value == null
            }
        ) {
            return PowderyMildewAscosporeResult(
                precipitationMm = precipitationMm,
                releaseConditionsMet = true,
                longestWetPeriodHours = null,
                wetPeriodMeanTemperatureCelsius = null,
                infectionConditionsMet = null
            )
        }

        val wetPeriods =
            ContinuousWetPeriodExtractor.extract(
                postReleaseWeather
            )

        if (wetPeriods.isEmpty()) {
            return PowderyMildewAscosporeResult(
                precipitationMm = precipitationMm,
                releaseConditionsMet = true,
                longestWetPeriodHours = 0,
                wetPeriodMeanTemperatureCelsius = null,
                infectionConditionsMet = false
            )
        }

        val evaluatedWetPeriods =
            wetPeriods
                .map { wetPeriod ->
                    WetPeriodEvaluation(
                        hours = wetPeriod.size,
                        meanTemperatureCelsius =
                            wetPeriod
                                .map {
                                    it.temperatureCelsius
                                }
                                .average()
                    )
                }

        if (evaluatedWetPeriods.any { !it.meanTemperatureCelsius.isFinite() }) {
            return PowderyMildewAscosporeResult(precipitationMm, true, null, null, null)
        }

        val qualifyingWetPeriod = evaluatedWetPeriods.filter { evaluation ->
                    evaluation
                        .meanTemperatureCelsius >=
                            MIN_INFECTION_TEMPERATURE_C &&
                            evaluation
                                .meanTemperatureCelsius <=
                            MAX_INFECTION_TEMPERATURE_C
                }
                .maxByOrNull {
                    it.hours
                }

        val longestWetPeriod =
            wetPeriods.maxByOrNull {
                it.size
            }

        val longestWetPeriodMeanTemperature =
            longestWetPeriod
                ?.map {
                    it.temperatureCelsius
                }
                ?.average()

        val infectionConditionsMet =
            qualifyingWetPeriod?.hours
                ?.let {
                    it >=
                            REQUIRED_INFECTION_WET_HOURS
                }
                ?: false

        return PowderyMildewAscosporeResult(
            precipitationMm = precipitationMm,
            releaseConditionsMet = true,
            longestWetPeriodHours =
                longestWetPeriod?.size,
            wetPeriodMeanTemperatureCelsius =
                longestWetPeriodMeanTemperature,
            infectionConditionsMet =
                infectionConditionsMet
        )
    }

    private fun emptyResult():
            PowderyMildewAscosporeResult {

        return PowderyMildewAscosporeResult(
            precipitationMm = null,
            releaseConditionsMet = false,
            longestWetPeriodHours = null,
            wetPeriodMeanTemperatureCelsius = null,
            infectionConditionsMet = null
        )
    }

    private data class WetPeriodEvaluation(
        val hours: Int,
        val meanTemperatureCelsius: Double
    )

    companion object {

        const val MIN_RELEASE_PRECIPITATION_MM =
            2.5

        const val MIN_RELEASE_TEMPERATURE_C =
            10.0

        const val MIN_INFECTION_TEMPERATURE_C =
            10.0

        const val MAX_INFECTION_TEMPERATURE_C =
            15.0

        const val REQUIRED_INFECTION_WET_HOURS =
            12
    }
}
