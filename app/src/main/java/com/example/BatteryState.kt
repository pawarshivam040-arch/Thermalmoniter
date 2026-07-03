package com.example

data class BatteryState(
    val temperature: Float = 0f,
    val isCharging: Boolean = false,
    val level: Int = 0,
    val isOverheating: Boolean = false,
    val wattage: Float = 0f,
    val cpuTemperature: Float = -1f,
    val gpuTemperature: Float = -1f,
    val voltage: Float = 0f,
    val alertThreshold: Float = 38.0f,
    val cycleCount: Int = -1,
    val healthPercentage: Float = -1f
)
