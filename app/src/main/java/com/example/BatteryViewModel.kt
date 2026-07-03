package com.example

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

class BatteryViewModel(application: Application) : AndroidViewModel(application) {
    private val repository: SessionRepository

    init {
        val dao = AppDatabase.getDatabase(application).chargingSessionDao()
        repository = SessionRepository(dao)
    }

    val sessions: StateFlow<List<ChargingSession>> = repository.allSessions
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    fun setAlertThreshold(threshold: Float) {
        BatteryRepository.setAlertThreshold(threshold)
    }
}
