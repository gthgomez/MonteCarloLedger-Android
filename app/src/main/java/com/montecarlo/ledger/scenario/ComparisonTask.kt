package com.montecarlo.ledger.scenario

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The two forecast forms share one calculation slot and one error, but retain separate results.
 * Edits, launch and publication run on the UI scope. Only the calculation leaves that scope.
 */
internal class ComparisonTask(private val scope: CoroutineScope) {
    private var job: Job? = null
    private var owner: MutableStateFlow<*>? = null
    private val failure = MutableStateFlow<String?>(null)
    val error = failure.asStateFlow()

    fun <T> invalidate(result: MutableStateFlow<T?>) {
        result.value = null
        if (owner === result) {
            job?.cancel()
            job = null
            owner = null
            failure.value = null
        }
    }

    fun <T> run(result: MutableStateFlow<T?>, calculate: () -> T): Job {
        job?.cancel()
        owner = result
        result.value = null
        failure.value = null
        return scope.launch {
            try {
                result.value = withContext(Dispatchers.Default) { calculate() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A CPU-bound calculation can throw after the user edits or replaces the plan.
                ensureActive()
                failure.value = e.message ?: "Unable to run this comparison."
            }
        }.also { job = it }
    }
}
