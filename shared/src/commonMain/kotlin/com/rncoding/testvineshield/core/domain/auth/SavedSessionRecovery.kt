package com.rncoding.testvineshield.core.domain.auth

import com.rncoding.testvineshield.core.domain.error.AppError
import com.rncoding.testvineshield.core.domain.error.StorageError

/** Only errors from reading/decoding the saved session permit session-only discard. */
fun canDiscardSavedSession(error: AppError): Boolean =
    error is StorageError.ReadError || error is StorageError.CorruptedData
