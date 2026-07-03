package com.example

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object BatteryRepository {
    private val _batteryState = MutableStateFlow(BatteryState())
    val batteryState: StateFlow<BatteryState> = _batteryState.asStateFlow()

    private val _temperatureHistory = MutableStateFlow<List<Float>>(emptyList())
    val temperatureHistory: StateFlow<List<Float>> = _temperatureHistory.asStateFlow()

    private const val MAX_HISTORY_SIZE = 60

    fun updateState(state: BatteryState) {
        // preserve the current alert threshold if the incoming state doesn't have it set explicitly
        val finalState = state.copy(alertThreshold = _batteryState.value.alertThreshold)
        _batteryState.value = finalState
        
        val currentList = _temperatureHistory.value.toMutableList()
        currentList.add(state.temperature)
        if (currentList.size > MAX_HISTORY_SIZE) {
            currentList.removeAt(0)
        }
        _temperatureHistory.value = currentList
    }

    fun setAlertThreshold(threshold: Float) {
        _batteryState.value = _batteryState.value.copy(alertThreshold = threshold)
    }
}
