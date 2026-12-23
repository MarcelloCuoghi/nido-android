package org.opennest.nido.runtime.travel

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.opennest.core.api.PhoneMotion
import org.opennest.core.api.PhoneMotion.ON_FOOT
import org.opennest.core.api.PhoneMotion.STATIONARY
import org.opennest.core.api.PhoneMotion.UNKNOWN

@OptIn(ExperimentalCoroutinesApi::class)
class TravelContextTest {
    private val sent = mutableListOf<Pair<Long, PhoneMotion>>()
    private val inputs = Channel<TravelInput>(Channel.UNLIMITED)

    private fun TestScope.collect() {
        backgroundScope.launch { inputs.consumeAsFlow().toPhoneMotion(testPolicy) { currentTime }.collect { sent += currentTime to it } }
        runCurrent()
    }

    private fun TestScope.at(time: Long, input: TravelInput) {
        advanceTimeBy(time - currentTime)
        inputs.trySend(input)
        runCurrent()
    }

    @Test
    fun `it starts unknown and expires without new data`() = runTest {
        collect()
        at(1_000, activity(Activity.STILL, 1_000))
        advanceTimeBy(200_000)
        assertEquals(listOf(0L to UNKNOWN, 1_000L to STATIONARY, 61_000L to UNKNOWN), sent)
    }

    @Test
    fun `it confirms only with new data`() = runTest {
        collect()
        at(0, activity(Activity.STILL, 0))
        at(9_000, activity(Activity.STILL, 9_000))
        advanceTimeBy(30_000)
        assertEquals(listOf(0L to UNKNOWN, 0L to STATIONARY, 10_000L to STATIONARY), sent)
        at(45_000, activity(Activity.STILL, 45_000))
        assertEquals(45_000L to STATIONARY, sent.last())
    }

    @Test
    fun `on foot is sent at once`() = runTest {
        collect()
        at(100, activity(Activity.STILL, 100))
        at(101, activity(Activity.ON_FOOT, 101))
        assertEquals(101L to ON_FOOT, sent.last())
    }

    @Test
    fun `AND-T44 losing the source or ending it is unknown`() = runTest {
        collect()
        at(100, activity(Activity.STILL, 100))
        at(200, TravelInput.SourceLost(TravelSource.ACTIVITY))
        assertEquals(200L to UNKNOWN, sent.last())
        at(300, activity(Activity.STILL, 300))
        inputs.close()
        runCurrent()
        assertEquals(300L to UNKNOWN, sent.last())
    }
}
