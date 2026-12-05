package com.vw.mib3.launcher.data.can

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.os.RemoteException
import android.util.Log
import com.tw.carinfoservice.CarServiceAidl
import com.tw.carinfoservice.CarServiceCallBack
import com.vw.mib3.launcher.data.prefs.LauncherPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Native Topway TS10 CAN Bus repository using explicit AIDL service binding to
 * `com.tw.carinfoservice` (`com.tw.carinfoservice.CarService.Bind`).
 *
 * Includes:
 * - Automatic odometer fallback: when the VW Gol CAN decoder reports -1 or 0 for total mileage,
 *   distance is integrated from speed * dt over the user-configured base odometer in DataStore.
 * - Simulator Mode: allows live testing of RPM, speed, temps, odometer, doors, and telltales
 *   without being connected to the car.
 */
class TopwayCanRepository(
    private val context: Context,
    private val preferences: LauncherPreferences
) {
    companion object {
        private const val TAG = "TopwayCanRepository"
        private const val TOPWAY_PACKAGE = "com.tw.carinfoservice"
        private const val TOPWAY_BIND_ACTION = "com.tw.carinfoservice.CarService.Bind"
        private const val ODOMETER_PERSIST_INTERVAL_MS = 10_000L
        private const val RECONNECT_DELAY_MS = 5_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var carService: CarServiceAidl? = null
    private var isBound = false
    private var reconnectJob: Job? = null

    private var hasValidCanOdometer = false
    private var fallbackOdometerKm: Double = 48200.0
    private var lastSpeedIntegrationMs: Long = 0L
    private var lastOdometerPersistMs: Long = 0L

    private val realState = MutableStateFlow(CarTelemetryState())
    private val simulatorState = MutableStateFlow(
        CarTelemetryState(
            isConnected = true,
            isSimulatorMode = true,
            speedKmh = 60,
            engineRpm = 2450,
            totalMileageKm = 48215.0,
            isUsingOdometerFallback = false,
            waterTempC = 90,
            ambientTempC = 23.5f,
            oilTempC = 94f,
            batteryVoltage = 14.2f,
            fuelVolumeLiters = 36.5f,
            avgFuelConsumption = 6.7f,
            tripAvgFuelConsumption = 6.3f,
            instantFuelConsumption = 5.4f,
            rangeKm = 460f,
            drivenDistanceKm = 24,
            drivingTimeMinutes = 31,
            headlightsOn = true
        )
    )

    private val _telemetry = MutableStateFlow(CarTelemetryState())
    val telemetry: StateFlow<CarTelemetryState> = _telemetry.asStateFlow()

    @Volatile
    private var simulatorEnabled: Boolean = false

    private val serviceCallback = object : CarServiceCallBack.Stub() {
        override fun onElectricVoltage(mVoltage: Float, mUnit: String?) {
            updateReal {
                it.copy(
                    batteryVoltage = mVoltage,
                    batteryVoltageUnit = mUnit?.ifBlank { "V" } ?: "V"
                )
            }
        }

        override fun onHeadlight(mHeadlight: Boolean) {
            updateReal { it.copy(headlightsOn = mHeadlight) }
        }

        override fun onDrivingTime(mDrivingTime: Int) {
            updateReal { it.copy(drivingTimeMinutes = mDrivingTime.coerceAtLeast(0)) }
        }

        override fun onTotal_Mileage(mTotal_Mileage: Float, mUnit: String?) {
            if (mTotal_Mileage > 0f) {
                hasValidCanOdometer = true
                updateReal {
                    it.copy(
                        totalMileageKm = mTotal_Mileage.toDouble(),
                        totalMileageUnit = mUnit?.ifBlank { "km" } ?: "km",
                        isUsingOdometerFallback = false
                    )
                }
            } else {
                // CAN returned -1 or 0: keep using fallback odometer
                hasValidCanOdometer = false
                updateReal {
                    it.copy(
                        totalMileageKm = fallbackOdometerKm,
                        isUsingOdometerFallback = true
                    )
                }
            }
        }

        override fun onRecharge_Mileage(mRecharge_Mileage: Float, mUnit: String?) {
            if (mRecharge_Mileage >= 0f) {
                updateReal { it.copy(rangeKm = mRecharge_Mileage) }
            }
        }

        override fun onAverage_Fuel_Consumption(mAverage_Fuel_Consumption: Float, mUnit: String?) {
            if (mAverage_Fuel_Consumption >= 0f) {
                updateReal {
                    it.copy(
                        avgFuelConsumption = mAverage_Fuel_Consumption,
                        fuelConsumptionUnit = mUnit?.ifBlank { "L/100km" } ?: "L/100km"
                    )
                }
            }
        }

        override fun onInstant_Fuel_Consumption(mInstant_Fuel_Consumption: Float, mUnit: String?) {
            if (mInstant_Fuel_Consumption >= 0f) {
                updateReal { it.copy(instantFuelConsumption = mInstant_Fuel_Consumption) }
            }
        }

        override fun onGear_Information(mGear_Information: Int) {
            updateReal { it.copy(gear = mGear_Information) }
        }

        override fun onMain_Driving_Seat_Belt(mMain_Driving_Seat_Belt: Boolean) {
            updateReal { it.copy(driverSeatbeltWarning = mMain_Driving_Seat_Belt) }
        }

        override fun onCo_Pilot_Seat_Belt(mCo_Pilot_Seat_Belt: Boolean) {
            updateReal { it.copy(passengerSeatbeltWarning = mCo_Pilot_Seat_Belt) }
        }

        override fun onHandbrake(mHandbrake: Boolean) {
            updateReal { it.copy(handbrakeEngaged = mHandbrake) }
        }

        override fun onLeft_Turn_Signal(mLeft_Turn_Signal: Boolean) {
            updateReal { it.copy(leftTurnSignal = mLeft_Turn_Signal) }
        }

        override fun onRight_Turn_Signal(mRight_Turn_Signal: Boolean) {
            updateReal { it.copy(rightTurnSignal = mRight_Turn_Signal) }
        }

        override fun onDouble_flash(mDouble_flash: Boolean) {
            updateReal { it.copy(hazardLights = mDouble_flash) }
        }

        override fun onInstantaneous_Speed(mInstantaneous_Speed: Int) {
            val safeSpeed = mInstantaneous_Speed.coerceIn(0, 320)
            updateReal { it.copy(speedKmh = safeSpeed) }
        }

        override fun onEngine_Speed(mEngine_Speed: Int) {
            val safeRpm = mEngine_Speed.coerceIn(0, 9000)
            updateReal { it.copy(engineRpm = safeRpm) }
        }

        override fun onWater_Temp(mWater_Temp: Int, mUnit: String?) {
            if (mWater_Temp > -40) {
                updateReal {
                    it.copy(
                        waterTempC = mWater_Temp,
                        waterTempUnit = mUnit?.ifBlank { "°C" } ?: "°C"
                    )
                }
            }
        }

        override fun onAmbient_Temp(mAmbient_Temp: Float, mUnit: String?) {
            if (mAmbient_Temp > -50f && mAmbient_Temp < 85f) {
                updateReal {
                    it.copy(
                        ambientTempC = mAmbient_Temp,
                        ambientTempUnit = mUnit?.ifBlank { "°C" } ?: "°C"
                    )
                }
            }
        }

        override fun onEngine_Oil_Temp(mEngine_Oil_Temp: Float, mUnit: String?) {
            if (mEngine_Oil_Temp > -40f) {
                updateReal { it.copy(oilTempC = mEngine_Oil_Temp) }
            }
        }

        override fun onOil_Volume(mOil_Volume: Float, mUnit: String?) {
            if (mOil_Volume >= 0f) {
                updateReal {
                    it.copy(
                        fuelVolumeLiters = mOil_Volume,
                        fuelVolumeUnit = mUnit?.ifBlank { "L" } ?: "L"
                    )
                }
            }
        }

        override fun onElectricity(mElectricity: Float) = Unit
        override fun onCharging(mCharging: Int) = Unit

        override fun onVoltageWarning(mVoltageWarning: Boolean) {
            updateReal { it.copy(voltageWarning = mVoltageWarning) }
        }

        override fun onCarReverse(mCarReverse: Boolean) {
            updateReal { it.copy(reverseGear = mCarReverse) }
        }

        override fun onLeftFrontDoor(mLeftFrontDoor: Boolean) {
            updateReal { it.copy(leftFrontDoorOpen = mLeftFrontDoor) }
        }

        override fun onRightFrontDoor(mRightFrontDoor: Boolean) {
            updateReal { it.copy(rightFrontDoorOpen = mRightFrontDoor) }
        }

        override fun onBackDoor(mBackDoor: Boolean) {
            updateReal { it.copy(backDoorOpen = mBackDoor) }
        }

        override fun onLeftRearDoor(mLeftFrontDoor: Boolean) {
            updateReal { it.copy(leftRearDoorOpen = mLeftFrontDoor) }
        }

        override fun onRightRearDoor(mRightFrontDoor: Boolean) {
            updateReal { it.copy(rightRearDoorOpen = mRightFrontDoor) }
        }

        override fun onExpand(bundle: Bundle?) = Unit
        override fun onOriginalCarVoltage(mVoltage: Float, mUnit: String?) {
            if (mVoltage > 0f) {
                updateReal { it.copy(batteryVoltage = mVoltage) }
            }
        }

        override fun onTransTemp(mTransTemp: Float, mUnit: String?) = Unit
        override fun onIntkeTemp(mIntkeTemp: Float, mUnit: String?) = Unit
        override fun onIntkePressure(mIntkePressure: Float, mUnit: String?) = Unit
        override fun onTurbocharged(mTurbocharged: Float, mUnit: String?) = Unit
        override fun onDrivingMode(mDrivingMode: Int) = Unit
        override fun onOffSign(mOffSign: Boolean) = Unit
        override fun onOnSign(mOnSign: Boolean) = Unit
        override fun onLFTirePressure(mLFTirePres: Float, mUnit: String?) = Unit
        override fun onRFTirePressure(mRFTirePres: Float, mUnit: String?) = Unit
        override fun onLRTirePressure(mLRTirePres: Float, mUnit: String?) = Unit
        override fun onRRTirePressure(mRRTirePres: Float, mUnit: String?) = Unit
        override fun onThrottle(mThrottle: Float, mUnit: String?) = Unit
        override fun onSteeringWheelAngle(mteeringWheelAngle: Float, mUnit: String?) = Unit
        override fun onEngineLoad(mEngineLoad: Float, mUnit: String?) = Unit
        override fun onFRAngle(mFRAngle: Float, mUnit: String?) = Unit
        override fun onLRAngle(mLRAngle: Float, mUnit: String?) = Unit
        override fun onMaintenanceMileage(mMaintenanceMileage: Float, mUnit: String?) = Unit
        override fun onMaintenanceTime(mMaintenanceTime: String?) = Unit

        override fun onOilWarning(mOilWarning: Boolean) {
            updateReal { it.copy(oilWarning = mOilWarning) }
        }

        override fun onDrivenDistance(mDrivenDistance: Int, mUnit: String?) {
            if (mDrivenDistance >= 0) {
                updateReal { it.copy(drivenDistanceKm = mDrivenDistance) }
            }
        }

        override fun onLFTireWarning(mTireWarningType: Int, mTireWarningValue: Int) = Unit
        override fun onRFTireWarning(mTireWarningType: Int, mTireWarningValue: Int) = Unit
        override fun onLRTireWarning(mTireWarningType: Int, mTireWarningValue: Int) = Unit
        override fun onRRTireWarning(mTireWarningType: Int, mTireWarningValue: Int) = Unit
        override fun onLFTireTemp(mTireTemp: Int, mUnit: String?) = Unit
        override fun onRFTireTemp(mTireTemp: Int, mUnit: String?) = Unit
        override fun onLRTireTemp(mTireTemp: Int, mUnit: String?) = Unit
        override fun onRRTireTemp(mTireTemp: Int, mUnit: String?) = Unit

        override fun onWashingFluidWarning(mWashingFluidWarning: Boolean) {
            updateReal { it.copy(washingFluidWarning = mWashingFluidWarning) }
        }

        override fun onRadar(
            mFLR: Int, mFCLR: Int, mFCRR: Int, mFRR: Int,
            mRightFR: Int, mRightCFR: Int, mRightCRR: Int, mRightRR: Int,
            mRRR: Int, mRCRR: Int, mRCLR: Int, mRLR: Int,
            mLeftRR: Int, mLeftCRR: Int, mLeftCFR: Int, mLeftFR: Int
        ) = Unit

        override fun onTrack(mTrack: Int) = Unit

        override fun onTurn_Signal(mTurn_Signal: Int) {
            updateReal {
                it.copy(
                    leftTurnSignal = mTurn_Signal == 1 || mTurn_Signal == 3,
                    rightTurnSignal = mTurn_Signal == 2 || mTurn_Signal == 3
                )
            }
        }

        override fun onAverage_Fuel_Consumption_For_This_Drive(
            mAverage_Fuel_Consumption: Float,
            mUnit: String?
        ) {
            if (mAverage_Fuel_Consumption >= 0f) {
                updateReal { it.copy(tripAvgFuelConsumption = mAverage_Fuel_Consumption) }
            }
        }

        override fun onExtendedInterface(bundle: Bundle?) = Unit
        override fun onMileage_For_This_Drive(mMileage: Float, mUnit: String?) {
            if (mMileage >= 0f) {
                updateReal { it.copy(drivenDistanceKm = mMileage.toInt()) }
            }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            Log.i(TAG, "Connected to Topway CarInfoService: $name")
            val aidl = CarServiceAidl.Stub.asInterface(service)
            carService = aidl
            updateReal { it.copy(isConnected = true) }

            scope.launch {
                try {
                    aidl.registerCarServiceCallBack(serviceCallback)
                    aidl.getData()
                    aidl.requestData()
                    pullInitialSnapshot(aidl)
                } catch (e: RemoteException) {
                    Log.e(TAG, "RemoteException initializing Topway CAN service", e)
                } catch (e: SecurityException) {
                    Log.e(TAG, "SecurityException accessing Topway CAN service", e)
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.w(TAG, "Disconnected from Topway CarInfoService")
            carService = null
            isBound = false
            updateReal { it.copy(isConnected = false) }
            scheduleReconnect()
        }

        override fun onBindingDied(name: ComponentName?) {
            Log.w(TAG, "Topway CarInfoService binding died")
            carService = null
            isBound = false
            updateReal { it.copy(isConnected = false) }
            scheduleReconnect()
        }
    }

    init {
        observePreferences()
        startOdometerFallbackLoop()
    }

    private fun observePreferences() {
        scope.launch {
            preferences.settingsFlow.collect { settings ->
                simulatorEnabled = settings.simulatorEnabled
                if (!hasValidCanOdometer) {
                    fallbackOdometerKm = settings.accumulatedOdometerKm
                    realState.update {
                        it.copy(
                            totalMileageKm = fallbackOdometerKm,
                            isUsingOdometerFallback = true
                        )
                    }
                }
                emitEffectiveTelemetry()
            }
        }
    }

    /**
     * Integrates distance (km/h * dt_hours) whenever real CAN total mileage is unavailable (-1 or 0).
     */
    private fun startOdometerFallbackLoop() {
        scope.launch {
            lastSpeedIntegrationMs = System.currentTimeMillis()
            lastOdometerPersistMs = lastSpeedIntegrationMs
            while (isActive) {
                delay(1_000L)
                val now = System.currentTimeMillis()
                val dtHours = (now - lastSpeedIntegrationMs) / 3_600_000.0
                lastSpeedIntegrationMs = now

                if (!simulatorEnabled && !hasValidCanOdometer) {
                    val speed = realState.value.speedKmh
                    if (speed > 0 && dtHours > 0.0 && dtHours < 0.05) {
                        fallbackOdometerKm += speed * dtHours
                        realState.update {
                            it.copy(
                                totalMileageKm = fallbackOdometerKm,
                                isUsingOdometerFallback = true
                            )
                        }
                        emitEffectiveTelemetry()

                        if (now - lastOdometerPersistMs >= ODOMETER_PERSIST_INTERVAL_MS) {
                            lastOdometerPersistMs = now
                            preferences.saveAccumulatedOdometerKm(fallbackOdometerKm)
                        }
                    }
                }
            }
        }
    }

    fun bind() {
        if (isBound) return
        val intent = Intent(TOPWAY_BIND_ACTION).apply {
            setPackage(TOPWAY_PACKAGE)
        }
        try {
            val bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            isBound = bound
            if (!bound) {
                Log.w(TAG, "Topway CarInfoService not available on this device; will retry.")
                scheduleReconnect()
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "Missing Topway USE_AIDL permission or restricted service", e)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to bind Topway CarInfoService", e)
        }
    }

    fun unbind() {
        reconnectJob?.cancel()
        val aidl = carService
        if (aidl != null) {
            try {
                aidl.unRegisterCarServiceCallBack(serviceCallback)
            } catch (_: Exception) {
            }
        }
        if (isBound) {
            try {
                context.unbindService(connection)
            } catch (_: Exception) {
            }
        }
        carService = null
        isBound = false
    }

    fun updateSimulatorState(transform: (CarTelemetryState) -> CarTelemetryState) {
        simulatorState.update { transform(it).copy(isSimulatorMode = true, isConnected = true) }
        if (simulatorEnabled) {
            emitEffectiveTelemetry()
        }
    }

    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(RECONNECT_DELAY_MS)
            if (!isBound) {
                bind()
            }
        }
    }

    private fun pullInitialSnapshot(aidl: CarServiceAidl) {
        try {
            val mileageArr = aidl.total_Mileage
            val mileage = mileageArr?.firstOrNull() ?: -1
            if (mileage > 0) {
                hasValidCanOdometer = true
            }

            val speed = aidl.instantaneous_Speed?.firstOrNull()?.coerceIn(0, 320) ?: 0
            val rpm = aidl.engine_Speed.coerceIn(0, 9000)
            val water = aidl.water_Temp?.firstOrNull()?.toInt()
            val ambient = aidl.ambient_Temp?.firstOrNull()
            val oilTemp = aidl.engine_Oil_Temp?.firstOrNull()
            val voltage = aidl.electricVoltage
            val fuelVol = aidl.oil_Volume
            val avgFuel = aidl.average_Fuel_Consumption
            val instFuel = aidl.instant_Fuel_Consumption
            val tripAvgFuel = aidl.average_Fuel_Consumption_For_This_Drive
            val range = aidl.recharge_Mileage?.firstOrNull()?.toFloat()
            val driven = aidl.drivenDistance?.firstOrNull()

            updateReal { current ->
                current.copy(
                    speedKmh = speed,
                    engineRpm = rpm,
                    totalMileageKm = if (mileage > 0) mileage.toDouble() else fallbackOdometerKm,
                    isUsingOdometerFallback = mileage <= 0,
                    waterTempC = if (water != null && water > -40) water else current.waterTempC,
                    ambientTempC = if (ambient != null && ambient > -50f && ambient < 85f) ambient else current.ambientTempC,
                    oilTempC = if (oilTemp != null && oilTemp > -40f) oilTemp else current.oilTempC,
                    batteryVoltage = if (voltage > 0f) voltage else current.batteryVoltage,
                    fuelVolumeLiters = if (fuelVol >= 0f) fuelVol else current.fuelVolumeLiters,
                    avgFuelConsumption = if (avgFuel >= 0f) avgFuel else current.avgFuelConsumption,
                    instantFuelConsumption = if (instFuel >= 0f) instFuel else current.instantFuelConsumption,
                    tripAvgFuelConsumption = if (tripAvgFuel >= 0f) tripAvgFuel else current.tripAvgFuelConsumption,
                    rangeKm = if (range != null && range >= 0f) range else current.rangeKm,
                    drivenDistanceKm = if (driven != null && driven >= 0) driven else current.drivenDistanceKm,
                    drivingTimeMinutes = aidl.drivingTime.coerceAtLeast(0),
                    gear = aidl.gear_Information,
                    handbrakeEngaged = aidl.handbrake == 1,
                    headlightsOn = aidl.headlight == 1,
                    driverSeatbeltWarning = aidl.main_Driving_Seat_Belt == 1,
                    passengerSeatbeltWarning = aidl.co_Pilot_Seat_Belt == 1,
                    leftTurnSignal = aidl.left_Turn_Signal == 1,
                    rightTurnSignal = aidl.right_Turn_Signal == 1,
                    hazardLights = aidl.double_flash == 1,
                    reverseGear = aidl.carReverse == 1,
                    voltageWarning = aidl.voltageWarning == 1,
                    oilWarning = aidl.oilWarning == 1,
                    washingFluidWarning = aidl.washingFluidWarning == 1
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Partial error reading initial Topway CAN snapshot", e)
        }
    }

    private fun updateReal(transform: (CarTelemetryState) -> CarTelemetryState) {
        realState.update(transform)
        if (!simulatorEnabled) {
            emitEffectiveTelemetry()
        }
    }

    private fun emitEffectiveTelemetry() {
        _telemetry.value = if (simulatorEnabled) {
            simulatorState.value.copy(isSimulatorMode = true)
        } else {
            realState.value.copy(isSimulatorMode = false)
        }
    }
}
