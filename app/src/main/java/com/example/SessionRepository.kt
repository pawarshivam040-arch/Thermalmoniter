package com.example

import kotlinx.coroutines.flow.Flow

class SessionRepository(private val dao: ChargingSessionDao) {
    val allSessions: Flow<List<ChargingSession>> = dao.getAllSessions()

    suspend fun insertSession(session: ChargingSession) {
        dao.insertSession(session)
    }
}
