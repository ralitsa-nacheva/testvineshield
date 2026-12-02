package com.rncoding.testvineshield.core.domain.auth

import com.rncoding.testvineshield.core.domain.datamodels.UserDomainModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged

class AuthenticatedUserProvider(
    private val authSessionCoordinator: AuthSessionCoordinator
) : AuthenticatedUserSource {

    override fun currentUserOrNull(): UserDomainModel? {
        return (authSessionCoordinator.authState.value as? AuthState.Authenticated)
            ?.user
    }

    override fun observeUser(): Flow<UserDomainModel?> {
        return authSessionCoordinator.authState
            .map { state ->
                (state as? AuthState.Authenticated)?.user
            }
            .distinctUntilChanged { previous, current -> previous === current }
    }
}