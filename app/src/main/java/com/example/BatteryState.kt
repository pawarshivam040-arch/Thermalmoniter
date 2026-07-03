package com.example

data class BatteryState(
    val temperature: Float = 0f,
    val isCharging: Boolean = false,
    val level: Int = 0,
    val isOverheating: Boolean = false,
    val wattage: Float = 0f
)
