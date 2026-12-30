/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate.overlay

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class OverlayTestScope(private val testScope: TestScope) {
    val backgroundScope: CoroutineScope = testScope.backgroundScope
    val isForbidden = MutableStateFlow(false)
    val hasSensorBounds = MutableStateFlow(false)
    val source = FakeHeartRateSource()
    val session = HeartRateSession(source, isForbidden, hasSensorBounds, testScope::currentTime)
    val demo = HeartRateDemo(testScope.backgroundScope, isForbidden, testScope::currentTime)

    fun runCurrent() = testScope.runCurrent()

    fun advanceTimeBy(delayMs: Long) = testScope.advanceTimeBy(delayMs)
}

fun runOverlayTest(block: suspend OverlayTestScope.() -> Unit) = runTest {
    OverlayTestScope(this).block()
}
