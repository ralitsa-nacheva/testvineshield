package com.rncoding.testvineshield.core.domain.error

enum class CatalogueFailure { NameRequired, TooLong, ReservedCode, Protected, Conflict, InUse, NotAllowed, Unavailable }
data class CatalogueError(val reason: CatalogueFailure) : AppError {
    override val userMessage = "The catalogue operation could not be completed."
    override val debugMessage = "Catalogue operation failed: ${reason.name}."
    override val cause: Throwable? = null
}
