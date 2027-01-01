package com.example.service

import com.example.data.model.FamilyMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Only the newest message of a burst is shown. While the TV is off, messages are held back;
 * when it turns on the latest one pops up and the others stay in the history.
 */
class PendingMessageGate(
    private val scope: CoroutineScope,
    private val isScreenOn: () -> Boolean,
    private val onSkipped: (FamilyMessage) -> Unit
) {
    private var pending: Pair<FamilyMessage, () -> Unit>? = null
    private var job: Job? = null

    @Synchronized
    fun submit(message: FamilyMessage, show: () -> Unit) {
        val current = pending
        if (current != null && current.first.createdAtMs > message.createdAtMs) {
            onSkipped(message)
        } else {
            current?.let { onSkipped(it.first) }
            pending = message to show
        }
        job?.cancel()
        job = scope.launch {
            delay(SETTLE_MS) // let the rest of a backlog arrive
            if (!isScreenOn()) {
                while (!isScreenOn()) delay(1_000L)
                delay(AFTER_WAKE_MS) // network may still be reconnecting and bring newer ones
            }
            take()?.invoke()
        }
    }

    @Synchronized
    private fun take(): (() -> Unit)? = pending?.second.also { pending = null }

    private companion object {
        const val SETTLE_MS = 1_500L
        const val AFTER_WAKE_MS = 6_000L
    }
}
