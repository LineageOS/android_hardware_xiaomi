/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate.overlay

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.lineageos.heartrate.overlay.HeartRateOverlayState.Hidden

/**
 * Decides when the heart rate overlay is shown.
 *
 * The HAL only lights up the fingerprint sensor while the progress sensor is registered, and a
 * measurement keeps the fingerprint HAL from seeing touches. So the progress sensor isn't
 * registered while the overlay must not be shown, and a session is dismissed by unregistering it.
 *
 * Everything in here runs on the main thread.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HeartRateSession(
    private val source: HeartRateSource,
    isForbidden: Flow<Boolean>,
    hasSensorBounds: Flow<Boolean>,
    private val elapsedRealtime: () -> Long,
) {
    private val _overlayState = MutableStateFlow<HeartRateOverlayState>(Hidden)
    val overlayState: StateFlow<HeartRateOverlayState> = _overlayState.asStateFlow()

    private val isBlocked: Flow<Boolean> =
        combine(isForbidden, hasSensorBounds) { isForbidden, hasSensorBounds ->
            isForbidden || !hasSensorBounds
        }

    /** The last time each app received a heart rate event. */
    private val sensorUsers = MutableStateFlow<Map<Int, Long>>(emptyMap())

    private val isSensorUserVisible: Flow<Boolean> =
        sensorUsers
            .map { it.keys }
            .distinctUntilChanged()
            .flatMapLatest { uids ->
                if (uids.isEmpty()) flowOf(false)
                else combine(uids.map { source.isUidVisible(it) }) { it.any { visible -> visible } }
            }

    private var lastSessionId = 0
    // Whether a session was dismissed, but the HAL didn't confirm it yet
    private var isAwaitingIdle = false
    private var ignoredDismissals = 0
    private var endSession: ((String) -> Unit)? = null

    fun dismiss() {
        endSession?.invoke("dismissed by the user")
    }

    /** Listens to the progress sensor whenever that's allowed. Never returns. */
    suspend fun run(): Unit = coroutineScope {
        launch {
            source.sensorUsers.collect { uid ->
                sensorUsers.update { it + (uid to elapsedRealtime()) }
            }
        }

        val isBlocked = isBlocked.stateIn(this)

        while (true) {
            if (ignoredDismissals > 0) {
                delay((ignoredDismissals * RETRY_DELAY_MS).coerceAtMost(MAX_RETRY_DELAY_MS))
            }
            if (!isAwaitingIdle) {
                isBlocked.first { !it }
            }
            listenUntilReleased(isBlocked)
        }
    }

    /** Keeps the progress sensor registered until something requires it to be released. */
    private suspend fun listenUntilReleased(isBlocked: StateFlow<Boolean>) {
        val link =
            MutableStateFlow(if (isAwaitingIdle) Link.Ignored() else Link.Idle(isConfirmed = false))
        try {
            coroutineScope {
                // The app may turn its sensor off right after the final value, so the result is
                // shown independently of the state of the HAL
                val result = MutableStateFlow<Link.Session?>(null)
                val shownId = MutableStateFlow<Int?>(null)
                val release = CompletableDeferred<String>()

                val end = { reason: String ->
                    result.value = null
                    if (link.value is Link.Session) {
                        release.complete(reason)
                    }
                }
                endSession = end

                launch {
                    source.progress.collect { progress ->
                        val next = nextLink(link.value, progress, hasResult = result.value != null)
                        if (next is Link.Session && next.state is HeartRateOverlayState.Done) {
                            result.value = next
                            link.value = Link.Ignored()
                        } else {
                            link.value = next
                        }
                    }
                }

                launch {
                    combine(link, isBlocked, ::Pair).collect { (current, isBlocked) ->
                        if (isBlocked) {
                            end("not allowed now")
                            if (current is Link.Idle) {
                                release.complete("not allowed now")
                            }
                        }
                    }
                }

                launch {
                    combine(link, result) { current, result ->
                            (current as? Link.Session ?: result)?.id
                        }
                        .distinctUntilChanged()
                        .collectLatest { id ->
                            if (id == null) {
                                return@collectLatest
                            }
                            // The HAL needs longer than this to detect a finger
                            val isVisible =
                                withTimeoutOrNull(USER_TIMEOUT_MS) {
                                    isSensorUserVisible.first { it }
                                }
                            if (isVisible == null) {
                                end("not used by an app on the screen")
                                return@collectLatest
                            }
                            shownId.value = id
                            if (result.value?.id != id) {
                                result.value = null
                            }
                            isSensorUserVisible.first { !it }
                            end("the app left the screen")
                        }
                }

                launch {
                    combine(link, result, shownId) { current, result, shownId ->
                            listOfNotNull(current as? Link.Session, result)
                                .firstOrNull { it.id == shownId }
                                ?.state ?: Hidden
                        }
                        .collect { _overlayState.value = it }
                }

                launch {
                    link
                        .map {
                            (it as? Link.Session)?.let { session ->
                                session.id to session.state::class
                            }
                        }
                        .distinctUntilChanged()
                        .collectLatest { session ->
                            if (session != null) {
                                delay(
                                    if (session.second == HeartRateOverlayState.Measuring::class)
                                        MEASURING_TIMEOUT_MS
                                    else WAITING_TIMEOUT_MS
                                )
                                end("timed out")
                            }
                        }
                }

                launch {
                    result.collectLatest {
                        if (it != null) {
                            delay(RESULT_DURATION_MS)
                            result.value = null
                        }
                    }
                }

                launch {
                    link
                        .map { it is Link.Ignored && it.canMeasure }
                        .distinctUntilChanged()
                        .collectLatest { canMeasure ->
                            if (canMeasure) {
                                delay(IDLE_TIMEOUT_MS)
                                ignoredDismissals++
                                release.complete("the HAL ignored the dismissal")
                            }
                        }
                }

                Log.d(TAG, "Releasing the sensor: ${release.await()}")
                coroutineContext.cancelChildren()
            }
        } finally {
            endSession = null
            _overlayState.value = Hidden
            isAwaitingIdle = link.value !is Link.Idle
        }
    }

    private fun nextLink(link: Link, progress: HeartRateProgress, hasResult: Boolean): Link {
        if (progress.state == HeartRateProgress.State.IDLE) {
            ignoredDismissals = 0
            if (!hasResult) {
                forgetFormerUsers()
            }
            return Link.Idle(isConfirmed = true)
        }
        return when (link) {
            is Link.Ignored ->
                Link.Ignored(canMeasure = progress.state != HeartRateProgress.State.DONE)
            is Link.Session -> link.copy(state = progress.toOverlayState(link.state))
            is Link.Idle ->
                if (progress.state == HeartRateProgress.State.DONE) {
                    Link.Ignored()
                } else {
                    // Otherwise the session may have started long ago, and so may its user
                    if (link.isConfirmed) {
                        forgetFormerUsers()
                    }
                    Link.Session(++lastSessionId, progress.toOverlayState(Hidden))
                }
        }
    }

    // The app op of the first event of a session can arrive before the session itself
    private fun forgetFormerUsers() {
        val oldest = elapsedRealtime() - RECENT_USER_MS
        sensorUsers.update { users -> users.filterValues { it >= oldest } }
    }

    /** What the HAL is doing, as far as we know. */
    private sealed interface Link {
        data class Idle(val isConfirmed: Boolean) : Link

        data class Session(val id: Int, val state: HeartRateOverlayState) : Link

        /**
         * The session is over for us, so everything until the next idle state is stale.
         * [canMeasure] is set if the HAL is in a state in which it could light up the sensor.
         */
        data class Ignored(val canMeasure: Boolean = false) : Link
    }

    companion object {
        private const val TAG = "HeartRateSession"

        /** Has to stay below the 500 ms the finger needs to be held to start a measurement. */
        const val USER_TIMEOUT_MS = 400L
        const val RECENT_USER_MS = 2_000L
        const val WAITING_TIMEOUT_MS = 30_000L
        /** The HAL gives up earlier than this, unless it died. */
        const val MEASURING_TIMEOUT_MS = 60_000L
        const val RESULT_DURATION_MS = 2_500L
        const val IDLE_TIMEOUT_MS = 300L
        const val RETRY_DELAY_MS = 1_000L
        const val MAX_RETRY_DELAY_MS = 30_000L
    }
}
