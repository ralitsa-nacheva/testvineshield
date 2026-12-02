package com.rncoding.testvineshield.core.domain.auth

import com.rncoding.testvineshield.core.domain.datamodels.UserDomainModel
import kotlinx.coroutines.flow.Flow

interface AuthenticatedUserSource {
    fun currentUserOrNull(): UserDomainModel?
    fun observeUser(): Flow<UserDomainModel?>
}
