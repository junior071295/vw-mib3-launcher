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
 * Native Topway TS10 CAN Bus repository using explicit AIDL binding to
 * `com.tw.carinfoservice` (`com.tw.carinfoservice.CarService.Bind`).
 *
 * Features:
 * - Live CarServiceCallBack listener + 250ms CarServiceAidl polling backup (ignoring -1 sentinels).
 * - VW Gol polarity fixes:
 *     * Handbrake inverted (`!mHandbrake` and `getHandbrake() == 0`).
 *     * Turn signals (`onTurn_Signal` / `getTurn_Signal`): 1=LEFT, 2=RIGHT, 3=HAZARD, 0/-1=OFF,
 *       with swapped left/right callback correction for VW Gol CAN boxes.
 * - Automatic L/100km -> km/L conversion (`100f / value`) for average and instant consumption.
 * - Automatic odometer fallback & Trip odometer (`tripKm`) integrating `speedKmh * dt` in DataStore.
 * - Simulator Mode OFF by default (`isSimulatorEnabled = false`).
 */
class TopwayCanRepository(
    private val context: Context,
    private val preferences: LauncherPreferences
) {
    companion object {
        private const val TAG = "TopwayCanRepository"
        private const val TOPWAY_PACKAGE = "com.tw.carinfoservice"
        private const val TOPWAY_BIND_ACTION = "com.tw.carinfoservice.CarService.Bind"
        private const val POLLING_INTERVAL_MS = 250L
        private const val DISTANCE_INTEGRATION_MS = 500L
        private const val ODOMETER_PERSIST_INTERVAL_MS = 8_000L
        private const val RECONNECT_DELAY_MS = 4_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var carService: CarServiceAidl? = null
    private var isBound = false
    private var reconnectJob: Job? = null
    private var pollingJob: Job? = null

    @Volatile
    private var hasValidCanOdometer = false
    @Volatile
    private var hasRecentTurnSignalInt = false
    @Volatile
    private var lastDoorCallbackMs = 0L

    private var fallbackOdometerKm: Double = 0.0
    private var tripOdometerKm: Double = 0.0
    private var lastSpeedIntegrationMs: Long = 0L
    private var lastOdometerPersistMs: Long = 0L

    private val realState = MutableStateFlow(CarTelemetryState())
    private val simulatorState = MutableStateFlow(
        CarTelemetryState(
            isConnected = true,
            isSimulatorMode = true,
            speedKmh = 60,
            rpm = 2100,
            odometerKm = 124530.0,
            isUsingOdometerFallback = false,
            tripKm = 348.2,
            coolantTempC = 90,
            ambientTempC = 21.0f,
            oilTempC = 88.0f,
            batteryVoltage = 14.2f,
            fuelLiters = 34.0f,
            rangeKm = 420f,
            avgFuelKmL = 13.2f,
            instantFuelKmL = 14.8f,
            headlightsOn = true
        )
    )

    private val _telemetry = MutableStateFlow(CarTelemetryState())
    val telemetry: StateFlow<CarTelemetryState> = _telemetry.asStateFlow()

    @Volatile
    private var simulatorEnabled: Boolean = false

    private val serviceCallback = object : CarServiceCallBack.Stub() {

        override fun onElectricVoltage(mVoltage: Float, mUnit: String?) {
            if (isValidFloat(mVoltage) && mVoltage > 0f) {
                updateReal {
                    it.copy(
                        batteryVoltage = mVoltage,
                        batteryVoltageUnit = mUnit?.ifBlank { "V" } ?: "V"
                    )
                }
            }
        }

        override fun onOriginalCarVoltage(mVoltage: Float, mUnit: String?) {
            if (isValidFloat(mVoltage) && mVoltage > 0f) {
                updateReal {
                    it.copy(
                        batteryVoltage = mVoltage,
                        batteryVoltageUnit = mUnit?.ifBlank { "V" } ?: "V"
                    )
                }
            }
        }

        override fun onHeadlight(mHeadlight: Boolean) {
            updateReal { it.copy(headlightsOn = mHeadlight) }
        }

        override fun onDrivingTime(mDrivingTime: Int) {
            if (mDrivingTime >= 0) {
                updateReal { it.copy(drivingTimeMinutes = mDrivingTime) }
            }
        }

        override fun onTotal_Mileage(mTotal_Mileage: Float, mUnit: String?) {
            if (isValidFloat(mTotal_Mileage) && mTotal_Mileage > 0f) {
                hasValidCanOdometer = true
                updateReal {
                    it.copy(
                        odometerKm = mTotal_Mileage.toDouble(),
                        odometerUnit = mUnit?.ifBlank { "km" } ?: "km",
                        isUsingOdometerFallback = false
                    )
                }
            } else {
                hasValidCanOdometer = false
                updateReal {
                    it.copy(
                        odometerKm = fallbackOdometerKm,
                        isUsingOdometerFallback = true
                    )
                }
            }
        }

        override fun onRecharge_Mileage(mRecharge_Mileage: Float, mUnit: String?) {
            if (isValidFloat(mRecharge_Mileage) && mRecharge_Mileage >= 0f) {
                updateReal { it.copy(rangeKm = mRecharge_Mileage) }
            }
        }

        override fun onAverage_Fuel_Consumption(mAverage_Fuel_Consumption: Float, mUnit: String?) {
            val kmL = toKmPerLiter(mAverage_Fuel_Consumption, mUnit) ?: return
            updateReal { it.copy(avgFuelKmL = kmL) }
        }

        override fun onAverage_Fuel_Consumption_For_This_Drive(
            mAverage_Fuel_Consumption: Float,
            mUnit: String?
        ) {
            val kmL = toKmPerLiter(mAverage_Fuel_Consumption, mUnit) ?: return
            updateReal { current ->
                if (current.avgFuelKmL <= 0f) current.copy(avgFuelKmL = kmL) else current
            }
        }

        override fun onInstant_Fuel_Consumption(mInstant_Fuel_Consumption: Float, mUnit: String?) {
            val kmL = toKmPerLiter(mInstant_Fuel_Consumption, mUnit) ?: return
            updateReal { it.copy(instantFuelKmL = kmL) }
        }

        override fun onGear_Information(mGear_Information: Int) {
            if (mGear_Information >= 0) {
                updateReal { it.copy(gear = mGear_Information) }
            }
        }

        override fun onMain_Driving_Seat_Belt(mMain_Driving_Seat_Belt: Boolean) {
            updateReal { it.copy(driverSeatbeltWarning = mMain_Driving_Seat_Belt) }
        }

        override fun onCo_Pilot_Seat_Belt(mCo_Pilot_Seat_Belt: Boolean) {
            updateReal { it.copy(passengerSeatbeltWarning = mCo_Pilot_Seat_Belt) }
        }

        // VW Gol CAN polarity fix: inverted boolean so engaged/released reflects real lever state
        override fun onHandbrake(mHandbrake: Boolean) {
            updateReal { it.copy(handbrakeEngaged = !mHandbrake) }
        }

        // VW Gol CAN fix: individual left/right callbacks arrive inverted relative to turn stalk
        override fun onLeft_Turn_Signal(mLeft_Turn_Signal: Boolean) {
            if (!hasRecentTurnSignalInt) {
                updateReal { it.copy(rightTurnSignal = mLeft_Turn_Signal) }
            }
        }

        override fun onRight_Turn_Signal(mRight_Turn_Signal: Boolean) {
            if (!hasRecentTurnSignalInt) {
                updateReal { it.copy(leftTurnSignal = mRight_Turn_Signal) }
            }
        }

        override fun onDouble_flash(mDouble_flash: Boolean) {
            updateReal {
                it.copy(
                    hazardLights = mDouble_flash,
                    leftTurnSignal = if (mDouble_flash) true else it.leftTurnSignal,
                    rightTurnSignal = if (mDouble_flash) true else it.rightTurnSignal
                )
            }
        }

        // Authoritative VW Gol turn signal mapping: 1=LEFT, 2=RIGHT, 3=HAZARD, 0/-1=OFF
        override fun onTurn_Signal(mTurn_Signal: Int) {
            hasRecentTurnSignalInt = true
            applyTurnSignalCode(mTurn_Signal)
        }

        override fun onInstantaneous_Speed(mInstantaneous_Speed: Int) {
            if (mInstantaneous_Speed >= 0) {
                updateReal { it.copy(speedKmh = mInstantaneous_Speed.coerceIn(0, 260)) }
            }
        }

        override fun onEngine_Speed(mEngine_Speed: Int) {
            if (mEngine_Speed >= 0) {
                updateReal { it.copy(rpm = mEngine_Speed.coerceIn(0, 8500)) }
            }
        }

        override fun onWater_Temp(mWater_Temp: Int, mUnit: String?) {
            if (mWater_Temp != -1 && mWater_Temp > -40 && mWater_Temp < 200) {
                updateReal {
                    it.copy(
                        coolantTempC = mWater_Temp,
                        coolantTempUnit = mUnit?.ifBlank { "°C" } ?: "°C"
                    )
                }
            }
        }

        override fun onAmbient_Temp(mAmbient_Temp: Float, mUnit: String?) {
            if (isValidFloat(mAmbient_Temp) && mAmbient_Temp > -50f && mAmbient_Temp < 85f) {
                updateReal {
                    it.copy(
                        ambientTempC = mAmbient_Temp,
                        ambientTempUnit = mUnit?.ifBlank { "°C" } ?: "°C"
                    )
                }
            }
        }

        override fun onEngine_Oil_Temp(mEngine_Oil_Temp: Float, mUnit: String?) {
            if (isValidFloat(mEngine_Oil_Temp) && mEngine_Oil_Temp > -40f && mEngine_Oil_Temp < 220f) {
                updateReal { it.copy(oilTempC = mEngine_Oil_Temp) }
            }
        }

        override fun onOil_Volume(mOil_Volume: Float, mUnit: String?) {
            if (isValidFloat(mOil_Volume) && mOil_Volume >= 0f) {
                updateReal {
                    it.copy(
                        fuelLiters = mOil_Volume,
                        fuelUnit = mUnit?.ifBlank { "L" } ?: "L"
                    )
                }
            }
        }

        override fun onVoltageWarning(mVoltageWarning: Boolean) {
            updateReal { it.copy(voltageWarning = mVoltageWarning) }
        }

        override fun onCarReverse(mCarReverse: Boolean) {
            updateReal { it.copy(reverseGear = mCarReverse) }
        }

        override fun onLeftFrontDoor(mLeftFrontDoor: Boolean) {
            lastDoorCallbackMs = System.currentTimeMillis()
            updateReal { it.copy(leftFrontDoorOpen = mLeftFrontDoor) }
        }

        override fun onRightFrontDoor(mRightFrontDoor: Boolean) {
            lastDoorCallbackMs = System.currentTimeMillis()
            updateReal { it.copy(rightFrontDoorOpen = mRightFrontDoor) }
        }

        override fun onLeftRearDoor(mLeftFrontDoor: Boolean) {
            lastDoorCallbackMs = System.currentTimeMillis()
            updateReal { it.copy(leftRearDoorOpen = mLeftFrontDoor) }
        }

        override fun onRightRearDoor(mRightFrontDoor: Boolean) {
            lastDoorCallbackMs = System.currentTimeMillis()
            updateReal { it.copy(rightRearDoorOpen = mRightFrontDoor) }
        }

        override fun onBackDoor(mBackDoor: Boolean) {
            lastDoorCallbackMs = System.currentTimeMillis()
            updateReal { it.copy(backDoorOpen = mBackDoor) }
        }

        override fun onOilWarning(mOilWarning: Boolean) {
            updateReal { it.copy(oilWarning = mOilWarning) }
        }

        override fun onWashingFluidWarning(mWashingFluidWarning: Boolean) {
            updateReal { it.copy(washingFluidWarning = mWashingFluidWarning) }
        }

        override fun onElectricity(mElectricity: Float) = Unit
        override fun onCharging(mCharging: Int) = Unit
        override fun onExpand(bundle: Bundle?) = Unit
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
        override fun onDrivenDistance(mDrivenDistance: Int, mUnit: String?) = Unit
        override fun onLFTireWarning(mTireWarningType: Int, mTireWarningValue: Int) = Unit
        override fun onRFTireWarning(mTireWarningType: Int, mTireWarningValue: Int) = Unit
        override fun onLRTireWarning(mTireWarningType: Int, mTireWarningValue: Int) = Unit
        override fun onRRTireWarning(mTireWarningType: Int, mTireWarningValue: Int) = Unit
        override fun onLFTireTemp(mTireTemp: Int, mUnit: String?) = Unit
        override fun onRFTireTemp(mTireTemp: Int, mUnit: String?) = Unit
        override fun onLRTireTemp(mTireTemp: Int, mUnit: String?) = Unit
        override fun onRRTireTemp(mTireTemp: Int, mUnit: String?) = Unit
        override fun onRadar(
            mFLR: Int, mFCLR: Int, mFCRR: Int, mFRR: Int,
            mRightFR: Int, mRightCFR: Int, mRightCRR: Int, mRightRR: Int,
            mRRR: Int, mRCRR: Int, mRCLR: Int, mRLR: Int,
            mLeftRR: Int, mLeftCRR: Int, mLeftCFR: Int, mLeftFR: Int
        ) = Unit
        override fun onTrack(mTrack: Int) = Unit
        override fun onExtendedInterface(bundle: Bundle?) = Unit
        override fun onMileage_For_This_Drive(mMileage: Float, mUnit: String?) = Unit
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
                    pollCarServiceOnce(aidl)
                } catch (e: RemoteException) {
                    Log.e(TAG, "RemoteException initializing Topway CAN service", e)
                } catch (e: SecurityException) {
                    Log.e(TAG, "SecurityException accessing Topway CAN service", e)
                }
            }
            startPollingLoop()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.w(TAG, "Disconnected from Topway CarInfoService")
            pollingJob?.cancel()
            carService = null
            isBound = false
            updateReal { it.copy(isConnected = false) }
            scheduleReconnect()
        }

        override fun onBindingDied(name: ComponentName?) {
            Log.w(TAG, "Topway CarInfoService binding died")
            pollingJob?.cancel()
            carService = null
            isBound = false
            updateReal { it.copy(isConnected = false) }
            scheduleReconnect()
        }
    }

    init {
        observePreferences()
        startDistanceIntegrationLoop()
    }

    private fun observePreferences() {
        scope.launch {
            preferences.settingsFlow.collect { settings ->
                simulatorEnabled = settings.isSimulatorEnabled
                tripOdometerKm = settings.tripOdometerKm

                if (!hasValidCanOdometer) {
                    fallbackOdometerKm = settings.accumulatedOdometerKm
                    realState.update {
                        it.copy(
                            odometerKm = fallbackOdometerKm,
                            tripKm = tripOdometerKm,
                            isUsingOdometerFallback = true
                        )
                    }
                } else {
                    realState.update { it.copy(tripKm = tripOdometerKm) }
                }

                simulatorState.update { it.copy(tripKm = settings.tripOdometerKm) }
                emitEffectiveTelemetry()
            }
        }
    }

    /**
     * Backup polling loop every 250ms querying CarServiceAidl getters while bound,
     * explicitly ignoring -1 sentinel values so valid callback readings are never overwritten.
     */
    private fun startPollingLoop() {
        pollingJob?.cancel()
        pollingJob = scope.launch {
            while (isActive) {
                val aidl = carService
                if (aidl != null && !simulatorEnabled) {
                    pollCarServiceOnce(aidl)
                }
                delay(POLLING_INTERVAL_MS)
            }
        }
    }

    /**
     * Integrates `speedKmh * dt` continuously for both Trip Odometer (`tripKm`)
     * and fallback Total Odometer whenever CAN total mileage returns -1 or 0.
     */
    private fun startDistanceIntegrationLoop() {
        scope.launch {
            lastSpeedIntegrationMs = System.currentTimeMillis()
            lastOdometerPersistMs = lastSpeedIntegrationMs
            while (isActive) {
                delay(DISTANCE_INTEGRATION_MS)
                val now = System.currentTimeMillis()
                val dtHours = (now - lastSpeedIntegrationMs) / 3_600_000.0
                lastSpeedIntegrationMs = now

                if (dtHours <= 0.0 || dtHours > 0.05) continue

                val speed = if (simulatorEnabled) simulatorState.value.speedKmh else realState.value.speedKmh
                if (speed > 0) {
                    val deltaKm = speed * dtHours
                    tripOdometerKm += deltaKm

                    if (simulatorEnabled) {
                        simulatorState.update {
                            it.copy(
                                tripKm = tripOdometerKm,
                                odometerKm = it.odometerKm + deltaKm
                            )
                        }
                    } else {
                        if (!hasValidCanOdometer) {
                            fallbackOdometerKm += deltaKm
                        }
                        realState.update { current ->
                            current.copy(
                                tripKm = tripOdometerKm,
                                odometerKm = if (hasValidCanOdometer) current.odometerKm else fallbackOdometerKm,
                                isUsingOdometerFallback = !hasValidCanOdometer
                            )
                        }
                    }
                    emitEffectiveTelemetry()

                    if (now - lastOdometerPersistMs >= ODOMETER_PERSIST_INTERVAL_MS) {
                        lastOdometerPersistMs = now
                        preferences.saveTripOdometerKm(tripOdometerKm)
                        if (!simulatorEnabled && !hasValidCanOdometer) {
                            preferences.saveAccumulatedOdometerKm(fallbackOdometerKm)
                        }
                    }
                }
            }
        }
    }

    fun resetTripOdometer() {
        tripOdometerKm = 0.0
        realState.update { it.copy(tripKm = 0.0) }
        simulatorState.update { it.copy(tripKm = 0.0) }
        emitEffectiveTelemetry()
        scope.launch {
            preferences.resetTripOdometer()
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
                Log.w(TAG, "Topway CarInfoService not available on this device; scheduling retry.")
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
        pollingJob?.cancel()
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

    private fun pollCarServiceOnce(aidl: CarServiceAidl) {
        try {
            val speedRaw = aidl.instantaneous_Speed?.firstOrNull() ?: -1
            val rpmRaw = aidl.engine_Speed
            val waterRaw = aidl.water_Temp?.firstOrNull() ?: -1f
            val mileageRaw = aidl.total_Mileage?.firstOrNull() ?: -1
            val ambientRaw = aidl.ambient_Temp?.firstOrNull() ?: -1f
            val oilTempRaw = aidl.engine_Oil_Temp?.firstOrNull() ?: -1f
            val doorMask = aidl.door

            val voltageRaw = aidl.electricVoltage
            val fuelVolRaw = aidl.oil_Volume
            val rangeRaw = aidl.recharge_Mileage?.firstOrNull() ?: -1
            val avgFuelRaw = aidl.average_Fuel_Consumption
            val instFuelRaw = aidl.instant_Fuel_Consumption
            val handbrakeRaw = aidl.handbrake
            val turnSignalRaw = aidl.turn_Signal
            val leftTurnRaw = aidl.left_Turn_Signal
            val rightTurnRaw = aidl.right_Turn_Signal
            val hazardRaw = aidl.double_flash
            val headlightRaw = aidl.headlight
            val driverBeltRaw = aidl.main_Driving_Seat_Belt
            val passBeltRaw = aidl.co_Pilot_Seat_Belt
            val washerRaw = aidl.washingFluidWarning
            val reverseRaw = aidl.carReverse
            val voltageWarnRaw = aidl.voltageWarning
            val oilWarnRaw = aidl.oilWarning

            if (mileageRaw > 0) {
                hasValidCanOdometer = true
            }

            val now = System.currentTimeMillis()
            val canUseDoorMask = doorMask >= 0 && (now - lastDoorCallbackMs > 2_000L)

            updateReal { current ->
                val newAvgKmL = toKmPerLiter(avgFuelRaw, null) ?: current.avgFuelKmL
                val newInstKmL = toKmPerLiter(instFuelRaw, null) ?: current.instantFuelKmL

                val (leftT, rightT, hazardT) = resolvePolledTurnSignals(
                    turnSignalRaw = turnSignalRaw,
                    leftTurnRaw = leftTurnRaw,
                    rightTurnRaw = rightTurnRaw,
                    hazardRaw = hazardRaw,
                    current = current
                )

                current.copy(
                    speedKmh = if (speedRaw >= 0) speedRaw.coerceIn(0, 260) else current.speedKmh,
                    rpm = if (rpmRaw >= 0) rpmRaw.coerceIn(0, 8500) else current.rpm,
                    coolantTempC = if (isValidFloat(waterRaw) && waterRaw > -40f && waterRaw < 200f) {
                        waterRaw.toInt()
                    } else {
                        current.coolantTempC
                    },
                    odometerKm = if (mileageRaw > 0) {
                        mileageRaw.toDouble()
                    } else if (!hasValidCanOdometer) {
                        fallbackOdometerKm
                    } else {
                        current.odometerKm
                    },
                    isUsingOdometerFallback = !hasValidCanOdometer,
                    ambientTempC = if (isValidFloat(ambientRaw) && ambientRaw > -50f && ambientRaw < 85f) {
                        ambientRaw
                    } else {
                        current.ambientTempC
                    },
                    oilTempC = if (isValidFloat(oilTempRaw) && oilTempRaw > -40f && oilTempRaw < 220f) {
                        oilTempRaw
                    } else {
                        current.oilTempC
                    },
                    batteryVoltage = if (isValidFloat(voltageRaw) && voltageRaw > 0f) voltageRaw else current.batteryVoltage,
                    fuelLiters = if (isValidFloat(fuelVolRaw) && fuelVolRaw >= 0f) fuelVolRaw else current.fuelLiters,
                    rangeKm = if (rangeRaw >= 0) rangeRaw.toFloat() else current.rangeKm,
                    avgFuelKmL = newAvgKmL,
                    instantFuelKmL = newInstKmL,
                    // Inverted VW Gol handbrake polarity: 0 = engaged, 1 = released, -1 = ignore
                    handbrakeEngaged = when (handbrakeRaw) {
                        0 -> true
                        1 -> false
                        else -> current.handbrakeEngaged
                    },
                    headlightsOn = if (headlightRaw == 0 || headlightRaw == 1) headlightRaw == 1 else current.headlightsOn,
                    driverSeatbeltWarning = if (driverBeltRaw == 0 || driverBeltRaw == 1) driverBeltRaw == 1 else current.driverSeatbeltWarning,
                    passengerSeatbeltWarning = if (passBeltRaw == 0 || passBeltRaw == 1) passBeltRaw == 1 else current.passengerSeatbeltWarning,
                    washingFluidWarning = if (washerRaw == 0 || washerRaw == 1) washerRaw == 1 else current.washingFluidWarning,
                    reverseGear = if (reverseRaw == 0 || reverseRaw == 1) reverseRaw == 1 else current.reverseGear,
                    voltageWarning = if (voltageWarnRaw == 0 || voltageWarnRaw == 1) voltageWarnRaw == 1 else current.voltageWarning,
                    oilWarning = if (oilWarnRaw == 0 || oilWarnRaw == 1) oilWarnRaw == 1 else current.oilWarning,
                    leftTurnSignal = leftT,
                    rightTurnSignal = rightT,
                    hazardLights = hazardT,
                    leftFrontDoorOpen = if (canUseDoorMask) (doorMask and 0x01) != 0 else current.leftFrontDoorOpen,
                    rightFrontDoorOpen = if (canUseDoorMask) (doorMask and 0x02) != 0 else current.rightFrontDoorOpen,
                    leftRearDoorOpen = if (canUseDoorMask) (doorMask and 0x04) != 0 else current.leftRearDoorOpen,
                    rightRearDoorOpen = if (canUseDoorMask) (doorMask and 0x08) != 0 else current.rightRearDoorOpen,
                    backDoorOpen = if (canUseDoorMask) (doorMask and 0x10) != 0 else current.backDoorOpen
                )
            }
        } catch (e: RemoteException) {
            Log.w(TAG, "RemoteException polling Topway CAN getters", e)
        } catch (e: Exception) {
            Log.w(TAG, "Error polling Topway CAN getters: ${e.message}")
        }
    }

    private fun applyTurnSignalCode(code: Int) {
        updateReal {
            when (code) {
                1 -> it.copy(leftTurnSignal = true, rightTurnSignal = false, hazardLights = false)
                2 -> it.copy(leftTurnSignal = false, rightTurnSignal = true, hazardLights = false)
                3 -> it.copy(leftTurnSignal = true, rightTurnSignal = true, hazardLights = true)
                0, -1 -> it.copy(leftTurnSignal = false, rightTurnSignal = false, hazardLights = false)
                else -> it
            }
        }
    }

    private fun resolvePolledTurnSignals(
        turnSignalRaw: Int,
        leftTurnRaw: Int,
        rightTurnRaw: Int,
        hazardRaw: Int,
        current: CarTelemetryState
    ): Triple<Boolean, Boolean, Boolean> {
        if (turnSignalRaw in 0..3) {
            return when (turnSignalRaw) {
                1 -> Triple(true, false, false)
                2 -> Triple(false, true, false)
                3 -> Triple(true, true, true)
                else -> Triple(false, false, false)
            }
        }
        val hazard = if (hazardRaw == 0 || hazardRaw == 1) hazardRaw == 1 else current.hazardLights
        if (hazard) return Triple(true, true, true)

        // Swapped left/right getter fallback for VW Gol when getTurn_Signal() returns -1
        val left = if (rightTurnRaw == 0 || rightTurnRaw == 1) rightTurnRaw == 1 else current.leftTurnSignal
        val right = if (leftTurnRaw == 0 || leftTurnRaw == 1) leftTurnRaw == 1 else current.rightTurnSignal
        return Triple(left, right, false)
    }

    private fun isValidFloat(value: Float): Boolean {
        return !value.isNaN() && !value.isInfinite() && value != -1f
    }

    /**
     * Converts fuel consumption reported by CAN to km/L.
     * - Ignores -1 or <= 0 values.
     * - Keeps km/L values directly when unit specifies km/L.
     * - Converts L/100km to km/L via `100f / value`.
     */
    private fun toKmPerLiter(rawValue: Float, unit: String?): Float? {
        if (!isValidFloat(rawValue) || rawValue <= 0.1f) return null
        val u = unit?.lowercase().orEmpty()
        val kmL = if (u.contains("km/l")) {
            rawValue
        } else {
            100f / rawValue
        }
        return kmL.coerceIn(0f, 99.9f)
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
