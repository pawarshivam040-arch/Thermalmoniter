package com.example

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BatteryMonitorService : Service() {

    private val CHANNEL_ID = "BatteryMonitorChannel"
    private val NOTIFICATION_ID = 1
    private val OVERHEAT_NOTIFICATION_ID = 2

    private var lastOverheatAlertTime = 0L
    private val OVERHEAT_COOLDOWN_MS = 60000L // 1 minute cooldown

    private var sessionRepository: SessionRepository? = null
    private var chargingStartTime = 0L
    private var chargingStartLevel = -1
    private var wasCharging = false

    private fun getThermalTemperatures(): Pair<Float, Float> {
        var cpuTemp = -1f
        var gpuTemp = -1f
        
        try {
            val dir = java.io.File("/sys/class/thermal/")
            if (dir.exists() && dir.isDirectory) {
                val zones = dir.listFiles()?.filter { it.name.startsWith("thermal_zone") }
                zones?.forEach { zone ->
                    val typeFile = java.io.File(zone, "type")
                    val tempFile = java.io.File(zone, "temp")
                    if (typeFile.exists() && tempFile.exists()) {
                        val type = typeFile.readText().trim().lowercase()
                        val tempStr = tempFile.readText().trim()
                        val temp = tempStr.toFloatOrNull() ?: return@forEach
                        
                        // some nodes report temp in millidegrees Celsius
                        val tempC = if (temp > 1000) temp / 1000f else temp
                        
                        if (type.contains("cpu")) {
                            cpuTemp = maxOf(cpuTemp, tempC)
                        } else if (type.contains("gpu")) {
                            gpuTemp = maxOf(gpuTemp, tempC)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            // Ignore
        }
        
        return Pair(cpuTemp, gpuTemp)
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                val rawTemp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
                val tempCelsius = rawTemp / 10.0f
                
                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                                 status == BatteryManager.BATTERY_STATUS_FULL
                
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                val batteryPct = if (scale > 0) (level * 100 / scale) else 0

                val currentThreshold = BatteryRepository.batteryState.value.alertThreshold
                val isOverheating = tempCelsius >= currentThreshold

                val batteryManager = context?.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                val voltageMv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
                val currentMicroAmps = batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
                val voltageVolts = voltageMv / 1000f
                // Current might be returned in milliamperes instead of microamperes depending on the OEM.
                // However, the standard is microamperes.
                val currentAmps = kotlin.math.abs(currentMicroAmps) / 1000000f
                val wattage = if (isCharging) voltageVolts * currentAmps else 0f
                
                val (cpuTemp, gpuTemp) = getThermalTemperatures()
                
                val cycleCount = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    intent.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1)
                } else {
                    val batteryManager = context?.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                    batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) ?: -1
                }
                
                // Very rough estimation: 500 cycles -> 80% health.
                // We use cycleCount if valid. Otherwise we fallback to -1.
                var healthPercentage = -1f
                if (cycleCount > 0) {
                    healthPercentage = 100f - (cycleCount / 500f) * 20f
                    if (batteryPct >= 95 && voltageVolts in 3.0f..4.1f) {
                        healthPercentage -= 5f // Penalty for low voltage at high charge
                    }
                    healthPercentage = healthPercentage.coerceIn(0f, 100f)
                }

                handleChargingSession(isCharging, batteryPct)

                BatteryRepository.updateState(
                    BatteryState(
                        temperature = tempCelsius,
                        isCharging = isCharging,
                        level = batteryPct,
                        isOverheating = isOverheating,
                        wattage = wattage,
                        cpuTemperature = cpuTemp,
                        gpuTemperature = gpuTemp,
                        voltage = voltageVolts,
                        cycleCount = cycleCount,
                        healthPercentage = healthPercentage
                    )
                )

                if (isOverheating) {
                    checkAndTriggerOverheatAlert(tempCelsius)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        
        val dao = AppDatabase.getDatabase(this).chargingSessionDao()
        sessionRepository = SessionRepository(dao)

        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        registerReceiver(batteryReceiver, filter)
    }

    private fun handleChargingSession(isCharging: Boolean, currentLevel: Int) {
        if (isCharging && !wasCharging) {
            // Started charging
            chargingStartTime = System.currentTimeMillis()
            chargingStartLevel = currentLevel
            wasCharging = true
        } else if (!isCharging && wasCharging) {
            // Stopped charging
            if (chargingStartTime > 0 && chargingStartLevel >= 0) {
                val endTime = System.currentTimeMillis()
                val endLevel = currentLevel
                val durationMs = endTime - chargingStartTime
                val durationHours = durationMs / (1000f * 60 * 60)
                
                if (durationHours > 0 && endLevel > chargingStartLevel) {
                    val speedPctPerHour = (endLevel - chargingStartLevel) / durationHours
                    
                    val session = ChargingSession(
                        startTime = chargingStartTime,
                        endTime = endTime,
                        startLevel = chargingStartLevel,
                        endLevel = endLevel,
                        speedPctPerHour = speedPctPerHour
                    )
                    
                    // Launch coroutine to save session
                    CoroutineScope(Dispatchers.IO).launch {
                        sessionRepository?.insertSession(session)
                    }
                }
            }
            wasCharging = false
            chargingStartTime = 0
            chargingStartLevel = -1
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = createForegroundNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID, 
                notification, 
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(batteryReceiver)
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Battery Monitor",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Monitors battery state continuously"
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun createForegroundNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Battery Monitoring Active")
            .setContentText("Keeping an eye on your battery temperature.")
            .setSmallIcon(android.R.drawable.ic_lock_idle_charging)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun checkAndTriggerOverheatAlert(temp: Float) {
        val currentTime = System.currentTimeMillis()
        if (currentTime - lastOverheatAlertTime > OVERHEAT_COOLDOWN_MS) {
            lastOverheatAlertTime = currentTime
            
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            
            val alertChannelId = "BatteryOverheatChannel"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    alertChannelId,
                    "Overheat Alerts",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Alerts when battery overheats"
                }
                manager.createNotificationChannel(channel)
            }

            val notification = NotificationCompat.Builder(this, alertChannelId)
                .setContentTitle("Overheating Warning!")
                .setContentText("Battery temperature is at ${temp}°C. Unplug charger or cool down device.")
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .build()

            manager.notify(OVERHEAT_NOTIFICATION_ID, notification)
        }
    }
}
