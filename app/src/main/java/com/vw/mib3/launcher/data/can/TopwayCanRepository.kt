package com.vw.mib3.launcher.data.can

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.util.Log
import com.tw.carinfoservice.CarServiceAidl
import com.tw.carinfoservice.CarServiceCallBack
import com.vw.mib3.launcher.data.prefs.LauncherPreferences
import com.vw.mib3.launcher.data.topway.TwUtilBridge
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
import kotlin.math.roundToInt

/**
 * Native Topway TS10 CAN Bus repository using explicit AIDL binding to
 * `com.tw.carinfoservice` (`com.tw.carinfoservice.CarService.Bind`).
 *
 * Reliability improvements for Topway TS10 + VW Gol:
 * - Calls `registerCarServiceCallBack`, `getData()`, and `requestData()` on connect, on resume,
 *   and periodically every ~2.5s so the Topway MCU keeps querying dynamic VW engine/cluster frames
 *   (RPM, speed, odometer, coolant temp, oil temp) rather than only body events.
 * - Isolates every single AIDL getter inside `safeCall {}` so an unsupported getter never aborts polling.
 * - Handles both `[value, unit]` and `[flag, value]` Topway array layouts safely.
 * - Captures `onExpand(Bundle)` / `onExtendedInterface(Bundle)` telemetry keys and exposes a full
 *   live diagnostic string for Settings.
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
        private const val REFRESH_DATA_EVERY_N_POLLS = 10 // every 2.5 seconds
        private const val DISTANCE_INTEGRATION_MS = 500L
        private const val ODOMETER_PERSIST_INTERVAL_MS = 8_000L
        private const val RECONNECT_DELAY_MS = 4_000L

        // Exact Topway VW Gol CAN Bus TWUtil protocol decoded from com.tw.car.VWActivity & com.tw.carinfoservice
        private const val VW_TW_HANDLER_NAME = "VwMib3CarInfo"
        private const val VW_CAN_WHAT = 0x0501
        private const val VW_CAN_TEMP_WHAT = 0x0508
        private const val VW_CAN_ENGINE_SPEED_WHAT = 0x050b
        private const val VW_CAN_REQ_CMD = 0x90
        private const val VW_CAN_INFO_ID = 0x41
        private const val VW_TW_POLL_INTERVAL_MS = 1_200L
        private val VW_CAN_CHANNELS = shortArrayOf(
            0x010a, 0x0501, 0x0507, 0x0508, 0x050b, 0x050c, 0x050e,
            0x010b, 0x0201, 0x020b, 0x9f1c.toShort()
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val vwTwUtil = TwUtilBridge("VwCanTwUtil")

    @Volatile
    private var carService: CarServiceAidl? = null
    private var isBound = false
    private var reconnectJob: Job? = null
    private var pollingJob: Job? = null
    private var vwTwPollingJob: Job? = null

    @Volatile
    private var hasValidCanOdometer = false
    @Volatile
    private var lastDoorCallbackMs = 0L
    @Volatile
    private var lastTurnCallbackMs = 0L
    @Volatile
    private var lastVwTwPacketMs = 0L
    @Volatile
    private var lastRpm050bMs = 0L
    @Volatile
    private var lastAidlRpmMs = 0L
    @Volatile
    private var lastVw41NonZeroRpmMs = 0L
    @Volatile
    private var lastVw41NonZeroSpeedMs = 0L
    @Volatile
    private var vwTwPackets = 0
    @Volatile
    private var vwTwLastInfo = ""
    @Volatile
    private var vwTw050bInfo = ""
    private val vwTwOtherFrames = java.util.concurrent.ConcurrentHashMap<Int, String>()
    @Volatile
    private var callbackHits = 0
    @Volatile
    private var lastExpandKeys = ""
    @Volatile
    private var invertTurnSignals = false
    @Volatile
    private var simulatorEnabled = false

    private var fallbackOdometerKm: Double = 0.0
    private var tripOdometerKm: Double = 0.0
    private var lastSpeedIntegrationMs: Long = 0L
    private var lastOdometerPersistMs: Long = 0L

    private val vwTwHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                VW_CAN_ENGINE_SPEED_WHAT -> {
                    // Verified in com.tw.carinfoservice Lc/b/a/h/b$a:
                    // Enabled by TWUtil.write(0x050b, 3, 0); returns arg2=RPM, arg1=Speed
                    vwTwPackets++
                    val now = System.currentTimeMillis()
                    lastVwTwPacketMs = now
                    val rawSpd = msg.arg1
                    val rawRpm = msg.arg2
                    val hasRpm = rawRpm in 0..8500 && rawRpm != 0xFFFF
                    val hasSpd = rawSpd in 0..260 && rawSpd != 0xFFFF
                    if (hasRpm) lastRpm050bMs = now
                    vwTw050bInfo = "050b(spd=$rawSpd,rpm=$rawRpm)"
                    if (hasRpm || hasSpd) {
                        updateReal { cur ->
                            cur.copy(
                                isConnected = true,
                                rpm = if (hasRpm) rawRpm else cur.rpm,
                                speedKmh = if (hasSpd) rawSpd else cur.speedKmh
                            )
                        }
                    }
                    return
                }

                VW_CAN_TEMP_WHAT -> {
                    val data = msg.obj as? ByteArray ?: return
                    if (data.size >= 2) {
                        val temp = data[1].toInt()
                        if (temp in -40..80) {
                            updateReal { it.copy(isConnected = true, ambientTempC = temp.toFloat(), ambientTempUnit = "°C") }
                        }
                    }
                    return
                }

                VW_CAN_WHAT -> {
                    val data = msg.obj as? ByteArray ?: return
                    if (data.isEmpty()) return
                    vwTwPackets++
                    val now = System.currentTimeMillis()
                    lastVwTwPacketMs = now

                    if (msg.arg1 != VW_CAN_INFO_ID) {
                        val hex = data.take(8).joinToString("") { "%02X".format(it) }
                        vwTwOtherFrames[msg.arg1] = "0x%02X[%s]".format(msg.arg1, hex)
                        return
                    }

                    val subType = data[0].toInt() and 0xFF
                    when (subType) {
                        2 -> if (data.size >= 13) {
                            val rpm = ((data[1].toInt() and 0xFF) shl 8) or (data[2].toInt() and 0xFF)
                            val speedRaw100 = ((data[3].toInt() and 0xFF) shl 8) or (data[4].toInt() and 0xFF)
                            val speedKmh = (speedRaw100 / 100f).roundToInt().coerceIn(0, 260)
                            val volts = (((data[5].toInt() and 0xFF) shl 8) or (data[6].toInt() and 0xFF)) / 100f
                            val tempRaw = ((data[7].toInt() shl 8) or (data[8].toInt() and 0xFF)).toShort()
                            val ambientC = tempRaw / 10f
                            val odoKm = ((data[9].toInt() and 0xFF) shl 16) or
                                ((data[10].toInt() and 0xFF) shl 8) or
                                (data[11].toInt() and 0xFF)
                            val fuelLiters = (data[12].toInt() and 0xFF).toFloat()

                            if (odoKm > 0) hasValidCanOdometer = true
                            if (rpm > 0) lastVw41NonZeroRpmMs = now
                            if (speedKmh > 0) lastVw41NonZeroSpeedMs = now

                            val rawHex = data.joinToString("") { "%02X".format(it) }
                            vwTwLastInfo = "rpm=$rpm spd=$speedKmh odo=$odoKm V=%.2f T=%.1fC fuel=%.0fL [%s]"
                                .format(volts, ambientC, fuelLiters, rawHex)

                            // Do NOT overwrite live RPM from 0x050b or CarServiceAidl with 0 from 0x41!
                            val hasFreshExternalRpm = ((now - lastRpm050bMs) < 3_500L) || ((now - lastAidlRpmMs) < 3_500L)
                            updateReal { cur ->
                                val estimatedRange = if (cur.rangeKm > 0f) {
                                    cur.rangeKm
                                } else if (fuelLiters > 0f) {
                                    (fuelLiters * 12.5f)
                                } else {
                                    cur.rangeKm
                                }
                                val nextRpm = when {
                                    rpm > 0 -> rpm.coerceIn(0, 8500)
                                    hasFreshExternalRpm -> cur.rpm
                                    else -> 0
                                }
                                val nextSpeed = when {
                                    speedKmh > 0 -> speedKmh
                                    (now - lastRpm050bMs) < 3_500L -> cur.speedKmh
                                    else -> speedKmh
                                }
                                cur.copy(
                                    isConnected = true,
                                    rpm = nextRpm,
                                    speedKmh = nextSpeed,
                                    batteryVoltage = if (volts in 5f..20f) volts else cur.batteryVoltage,
                                    batteryVoltageUnit = "V",
                                    ambientTempC = if (ambientC in -40f..80f) ambientC else cur.ambientTempC,
                                    ambientTempUnit = "°C",
                                    odometerKm = if (odoKm > 0) odoKm.toDouble() else cur.odometerKm,
                                    odometerUnit = "km",
                                    isUsingOdometerFallback = !hasValidCanOdometer,
                                    fuelLiters = fuelLiters.coerceIn(0f, 80f),
                                    fuelUnit = "L",
                                    rangeKm = estimatedRange
                                )
                            }
                        }

                        1 -> if (data.size >= 2) {
                            val flags = data[1].toInt() and 0xFF
                            val seatbeltWarn = (flags and 0x80) == 0x80
                            val washerWarn = (flags and 0x40) == 0x40
                            val handbrakeUp = (flags and 0x20) != 0x20
                            updateReal {
                                it.copy(
                                    isConnected = true,
                                    driverSeatbeltWarning = seatbeltWarn,
                                    washingFluidWarning = washerWarn,
                                    handbrakeEngaged = handbrakeUp
                                )
                            }
                        }

                        3 -> if (data.size >= 2) {
                            val flags = data[1].toInt() and 0xFF
                            val lowFuelWarn = (flags and 0x80) == 0x80
                            val lowBattWarn = (flags and 0x40) == 0x40
                            updateReal {
                                it.copy(
                                    isConnected = true,
                                    oilWarning = lowFuelWarn || it.oilWarning,
                                    voltageWarning = lowBattWarn
                                )
                            }
                        }
                    }
                }
            }
        }
    }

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

    private val _canDebugSummary = MutableStateFlow("CAN: Esperando conexión con com.tw.carinfoservice...")
    val canDebugSummary: StateFlow<String> = _canDebugSummary.asStateFlow()

    private val serviceCallback = object : CarServiceCallBack.Stub() {

        override fun onElectricVoltage(mVoltage: Float, mUnit: String?) {
            callbackHits++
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
            callbackHits++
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
            callbackHits++
            updateReal { it.copy(headlightsOn = mHeadlight) }
        }

        override fun onDrivingTime(mDrivingTime: Int) {
            callbackHits++
            if (mDrivingTime >= 0) {
                updateReal { it.copy(drivingTimeMinutes = mDrivingTime) }
            }
        }

        override fun onTotal_Mileage(mTotal_Mileage: Float, mUnit: String?) {
            callbackHits++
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
            callbackHits++
            if (isValidFloat(mRecharge_Mileage) && mRecharge_Mileage >= 0f) {
                updateReal { it.copy(rangeKm = mRecharge_Mileage) }
            }
        }

        override fun onAverage_Fuel_Consumption(mAverage_Fuel_Consumption: Float, mUnit: String?) {
            callbackHits++
            val kmL = toKmPerLiter(mAverage_Fuel_Consumption, mUnit) ?: return
            updateReal { it.copy(avgFuelKmL = kmL) }
        }

        override fun onAverage_Fuel_Consumption_For_This_Drive(
            mAverage_Fuel_Consumption: Float,
            mUnit: String?
        ) {
            callbackHits++
            val kmL = toKmPerLiter(mAverage_Fuel_Consumption, mUnit) ?: return
            updateReal { current ->
                if (current.avgFuelKmL <= 0f) current.copy(avgFuelKmL = kmL) else current
            }
        }

        override fun onInstant_Fuel_Consumption(mInstant_Fuel_Consumption: Float, mUnit: String?) {
            callbackHits++
            val kmL = toKmPerLiter(mInstant_Fuel_Consumption, mUnit) ?: return
            updateReal { it.copy(instantFuelKmL = kmL) }
        }

        override fun onGear_Information(mGear_Information: Int) {
            callbackHits++
            if (mGear_Information >= 0) {
                updateReal { it.copy(gear = mGear_Information) }
            }
        }

        override fun onMain_Driving_Seat_Belt(mMain_Driving_Seat_Belt: Boolean) {
            callbackHits++
            updateReal { it.copy(driverSeatbeltWarning = mMain_Driving_Seat_Belt) }
        }

        override fun onCo_Pilot_Seat_Belt(mCo_Pilot_Seat_Belt: Boolean) {
            callbackHits++
            updateReal { it.copy(passengerSeatbeltWarning = mCo_Pilot_Seat_Belt) }
        }

        override fun onHandbrake(mHandbrake: Boolean) {
            callbackHits++
            updateReal { it.copy(handbrakeEngaged = !mHandbrake) }
        }

        override fun onLeft_Turn_Signal(mLeft_Turn_Signal: Boolean) {
            callbackHits++
            lastTurnCallbackMs = System.currentTimeMillis()
            updateReal {
                if (invertTurnSignals) it.copy(rightTurnSignal = mLeft_Turn_Signal)
                else it.copy(leftTurnSignal = mLeft_Turn_Signal)
            }
        }

        override fun onRight_Turn_Signal(mRight_Turn_Signal: Boolean) {
            callbackHits++
            lastTurnCallbackMs = System.currentTimeMillis()
            updateReal {
                if (invertTurnSignals) it.copy(leftTurnSignal = mRight_Turn_Signal)
                else it.copy(rightTurnSignal = mRight_Turn_Signal)
            }
        }

        override fun onDouble_flash(mDouble_flash: Boolean) {
            callbackHits++
            lastTurnCallbackMs = System.currentTimeMillis()
            updateReal {
                it.copy(
                    hazardLights = mDouble_flash,
                    leftTurnSignal = if (mDouble_flash) true else it.leftTurnSignal,
                    rightTurnSignal = if (mDouble_flash) true else it.rightTurnSignal
                )
            }
        }

        override fun onTurn_Signal(mTurn_Signal: Int) {
            callbackHits++
            lastTurnCallbackMs = System.currentTimeMillis()
            applyTurnSignalCode(mTurn_Signal)
        }

        override fun onInstantaneous_Speed(mInstantaneous_Speed: Int) {
            callbackHits++
            if (mInstantaneous_Speed >= 0) {
                updateReal { it.copy(speedKmh = mInstantaneous_Speed.coerceIn(0, 260)) }
            }
        }

        override fun onEngine_Speed(mEngine_Speed: Int) {
            callbackHits++
            if (mEngine_Speed >= 0) {
                lastAidlRpmMs = System.currentTimeMillis()
                updateReal { it.copy(rpm = mEngine_Speed.coerceIn(0, 8500)) }
            }
        }

        override fun onWater_Temp(mWater_Temp: Int, mUnit: String?) {
            callbackHits++
            if (mWater_Temp != -1 && mWater_Temp > -40 && mWater_Temp < 300) {
                val isFahrenheit = mUnit?.contains("F", ignoreCase = true) == true
                val tempC = if (isFahrenheit) ((mWater_Temp - 32) * 5 / 9) else mWater_Temp
                if (tempC in -39..180) {
                    updateReal {
                        it.copy(
                            coolantTempC = tempC,
                            coolantTempUnit = "°C"
                        )
                    }
                }
            }
        }

        override fun onAmbient_Temp(mAmbient_Temp: Float, mUnit: String?) {
            callbackHits++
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
            callbackHits++
            if (isValidFloat(mEngine_Oil_Temp) && mEngine_Oil_Temp > -40f && mEngine_Oil_Temp < 220f) {
                updateReal { it.copy(oilTempC = mEngine_Oil_Temp) }
            }
        }

        override fun onOil_Volume(mOil_Volume: Float, mUnit: String?) {
            callbackHits++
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
            callbackHits++
            updateReal { it.copy(voltageWarning = mVoltageWarning) }
        }

        override fun onCarReverse(mCarReverse: Boolean) {
            callbackHits++
            updateReal { it.copy(reverseGear = mCarReverse) }
        }

        override fun onLeftFrontDoor(mLeftFrontDoor: Boolean) {
            callbackHits++
            lastDoorCallbackMs = System.currentTimeMillis()
            updateReal { it.copy(leftFrontDoorOpen = mLeftFrontDoor) }
        }

        override fun onRightFrontDoor(mRightFrontDoor: Boolean) {
            callbackHits++
            lastDoorCallbackMs = System.currentTimeMillis()
            updateReal { it.copy(rightFrontDoorOpen = mRightFrontDoor) }
        }

        override fun onLeftRearDoor(mLeftFrontDoor: Boolean) {
            callbackHits++
            lastDoorCallbackMs = System.currentTimeMillis()
            updateReal { it.copy(leftRearDoorOpen = mLeftFrontDoor) }
        }

        override fun onRightRearDoor(mRightFrontDoor: Boolean) {
            callbackHits++
            lastDoorCallbackMs = System.currentTimeMillis()
            updateReal { it.copy(rightRearDoorOpen = mRightFrontDoor) }
        }

        override fun onBackDoor(mBackDoor: Boolean) {
            callbackHits++
            lastDoorCallbackMs = System.currentTimeMillis()
            updateReal { it.copy(backDoorOpen = mBackDoor) }
        }

        override fun onOilWarning(mOilWarning: Boolean) {
            callbackHits++
            updateReal { it.copy(oilWarning = mOilWarning) }
        }

        override fun onWashingFluidWarning(mWashingFluidWarning: Boolean) {
            callbackHits++
            updateReal { it.copy(washingFluidWarning = mWashingFluidWarning) }
        }

        override fun onExpand(bundle: Bundle?) {
            callbackHits++
            parseExtraBundle(bundle, "expand")
        }

        override fun onExtendedInterface(bundle: Bundle?) {
            callbackHits++
            parseExtraBundle(bundle, "ext")
        }

        override fun onElectricity(mElectricity: Float) = Unit
        override fun onCharging(mCharging: Int) = Unit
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
        override fun onMileage_For_This_Drive(mMileage: Float, mUnit: String?) = Unit
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            Log.i(TAG, "Connected to Topway CarInfoService: $name")
            val aidl = CarServiceAidl.Stub.asInterface(service)
            carService = aidl
            updateReal { it.copy(isConnected = true) }

            scope.launch {
                safeCall { aidl.registerCarServiceCallBack(serviceCallback) }
                safeCall { aidl.pauseData(serviceCallback, false) }
                safeCall { aidl.getData() }
                safeCall { aidl.requestData() }
                pollCarServiceOnce(aidl)
            }
            startPollingLoop()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.w(TAG, "Disconnected from Topway CarInfoService")
            pollingJob?.cancel()
            carService = null
            isBound = false
            updateReal { it.copy(isConnected = false) }
            _canDebugSummary.value = "CAN: Desconectado (reintentando...)"
            scheduleReconnect()
        }

        override fun onBindingDied(name: ComponentName?) {
            Log.w(TAG, "Topway CarInfoService binding died")
            pollingJob?.cancel()
            carService = null
            isBound = false
            updateReal { it.copy(isConnected = false) }
            _canDebugSummary.value = "CAN: Binding interrumpido (reintentando...)"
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
                invertTurnSignals = settings.invertTurnSignals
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

    private fun startPollingLoop() {
        pollingJob?.cancel()
        pollingJob = scope.launch {
            var pollCount = 0
            while (isActive) {
                val aidl = carService
                if (aidl != null && !simulatorEnabled) {
                    // Periodically wake up Topway MCU Vehicle Info CAN page (RPM, odometer, water/oil temp)
                    if (pollCount % REFRESH_DATA_EVERY_N_POLLS == 0) {
                        safeCall { aidl.getData() }
                        safeCall { aidl.requestData() }
                    }
                    pollCarServiceOnce(aidl)
                    pollCount++
                }
                delay(POLLING_INTERVAL_MS)
            }
        }
    }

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

    fun refreshCanStream() {
        startVwTwUtil()
        scope.launch {
            requestVwCanFrames()
            val aidl = carService ?: return@launch
            safeCall { aidl.getData() }
            safeCall { aidl.requestData() }
            pollCarServiceOnce(aidl)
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
        startVwTwUtil()
        if (isBound) {
            refreshCanStream()
            return
        }
        val intent = Intent(TOPWAY_BIND_ACTION).apply {
            setPackage(TOPWAY_PACKAGE)
        }
        try {
            val bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            isBound = bound
            if (!bound) {
                _canDebugSummary.value = buildVwCanStatusPrefix("CarInfoService no encontrado")
                scheduleReconnect()
            }
        } catch (e: SecurityException) {
            _canDebugSummary.value = buildVwCanStatusPrefix("Sin permiso USE_AIDL (${e.message})")
        } catch (e: Exception) {
            _canDebugSummary.value = buildVwCanStatusPrefix("Error AIDL (${e.message})")
        }
    }

    fun unbind() {
        reconnectJob?.cancel()
        pollingJob?.cancel()
        vwTwPollingJob?.cancel()
        vwTwUtil.close(VW_TW_HANDLER_NAME)
        val aidl = carService
        if (aidl != null) {
            safeCall { aidl.unRegisterCarServiceCallBack(serviceCallback) }
        }
        if (isBound) {
            safeCall { context.unbindService(connection) }
        }
        carService = null
        isBound = false
    }

    private fun startVwTwUtil() {
        if (!vwTwUtil.isOpened) {
            val opened = vwTwUtil.open(VW_CAN_CHANNELS)
            if (opened) {
                vwTwUtil.addHandler(VW_TW_HANDLER_NAME, vwTwHandler)
                // Exact command verified in com.tw.carinfoservice Lc/b/a/h/b;.u0(true):
                // Enables live 0x050b (arg2=RPM, arg1=Speed) streaming from the TS10 MCU!
                vwTwUtil.write(VW_CAN_ENGINE_SPEED_WHAT, 3, 0)
                Log.i(TAG, "Direct VW CAN TWUtil (0x0501 + 0x050b) opened successfully")
            }
        }
        if (vwTwUtil.isOpened && vwTwPollingJob?.isActive != true) {
            vwTwPollingJob = scope.launch {
                var cycle = 0
                while (isActive) {
                    if (!simulatorEnabled) {
                        if (cycle % 3 == 0) {
                            vwTwUtil.write(VW_CAN_ENGINE_SPEED_WHAT, 3, 0)
                        }
                        requestVwCanFrames()
                        cycle++
                    }
                    delay(VW_TW_POLL_INTERVAL_MS)
                }
            }
        }
    }

    private suspend fun requestVwCanFrames() {
        if (!vwTwUtil.isOpened) return
        // Exact 3-frame VW Gol poll sequence extracted from com.tw.car.VWActivity.onResume()
        vwTwUtil.write(VW_CAN_WHAT, VW_CAN_REQ_CMD, 2, byteArrayOf(VW_CAN_INFO_ID.toByte(), 0x02))
        delay(80L)
        vwTwUtil.write(VW_CAN_WHAT, VW_CAN_REQ_CMD, 2, byteArrayOf(VW_CAN_INFO_ID.toByte(), 0x01))
        delay(80L)
        vwTwUtil.write(VW_CAN_WHAT, VW_CAN_REQ_CMD, 2, byteArrayOf(VW_CAN_INFO_ID.toByte(), 0x03))
    }

    private fun buildVwCanStatusPrefix(aidlNote: String): String {
        val twNote = if (vwTwUtil.isOpened) {
            val parts = buildList {
                add(vwTwLastInfo.ifBlank { "esperando 0x41" })
                if (vwTw050bInfo.isNotBlank()) add(vwTw050bInfo)
                if (vwTwOtherFrames.isNotEmpty()) {
                    add(vwTwOtherFrames.values.take(4).joinToString(" "))
                }
            }.joinToString(" ")
            "VW-TWUtil OK(pkts=$vwTwPackets $parts)"
        } else {
            "VW-TWUtil OFF(${vwTwUtil.lastError ?: "N/A"})"
        }
        return "$twNote | $aidlNote"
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
            if (!isBound) bind()
        }
    }

    private fun parseExtraBundle(bundle: Bundle?, tag: String) {
        if (bundle == null || bundle.isEmpty) return
        val keys = bundle.keySet().orEmpty()
        lastExpandKeys = "$tag(${keys.joinToString(",")})"
        for (key in keys) {
            val lower = key.lowercase()
            val numVal = when (val raw = @Suppress("DEPRECATION") bundle.get(key)) {
                is Number -> raw.toFloat()
                is String -> raw.toFloatOrNull()
                else -> null
            } ?: continue
            if (!isValidFloat(numVal)) continue

            when {
                lower.contains("rpm") || lower.contains("engine_speed") -> {
                    if (numVal >= 0f) updateReal { it.copy(rpm = numVal.toInt().coerceIn(0, 8500)) }
                }
                lower.contains("speed") -> {
                    if (numVal >= 0f) updateReal { it.copy(speedKmh = numVal.toInt().coerceIn(0, 260)) }
                }
                lower.contains("water") || lower.contains("coolant") -> {
                    if (numVal > -40f && numVal < 200f) updateReal { it.copy(coolantTempC = numVal.toInt()) }
                }
                lower.contains("oil_temp") || lower.contains("oiltemp") -> {
                    if (numVal > -40f && numVal < 220f) updateReal { it.copy(oilTempC = numVal) }
                }
                lower.contains("mileage") || lower.contains("odometer") -> {
                    if (numVal > 0f) {
                        hasValidCanOdometer = true
                        updateReal { it.copy(odometerKm = numVal.toDouble(), isUsingOdometerFallback = false) }
                    }
                }
            }
        }
    }

    private fun pollCarServiceOnce(aidl: CarServiceAidl) {
        val speedArr = safeCall { aidl.instantaneous_Speed }
        val speedRaw = extractTopwayInt(speedArr)
        val rpmRaw = safeCall { aidl.engine_Speed } ?: -1
        val waterArr = safeCall { aidl.water_Temp }
        val waterRaw = extractTopwayTempC(waterArr)
        val mileageArr = safeCall { aidl.total_Mileage }
        val mileageRaw = extractTopwayInt(mileageArr)
        val ambientArr = safeCall { aidl.ambient_Temp }
        val ambientRaw = extractTopwayTempC(ambientArr)
        val oilTempArr = safeCall { aidl.engine_Oil_Temp }
        val oilTempRaw = extractTopwayTempC(oilTempArr)
        val doorMask = safeCall { aidl.door } ?: -1

        val voltageRaw = safeCall { aidl.electricVoltage } ?: -1f
        val origVoltageRaw = safeCall { aidl.originalCarVoltage } ?: -1f
        val fuelVolRaw = safeCall { aidl.oil_Volume } ?: -1f
        val rangeArr = safeCall { aidl.recharge_Mileage }
        val rangeRaw = extractTopwayInt(rangeArr)
        val avgFuelRaw = safeCall { aidl.average_Fuel_Consumption } ?: -1f
        val instFuelRaw = safeCall { aidl.instant_Fuel_Consumption } ?: -1f
        val handbrakeRaw = safeCall { aidl.handbrake } ?: -1
        val turnSignalRaw = safeCall { aidl.turn_Signal } ?: -1
        val leftTurnRaw = safeCall { aidl.left_Turn_Signal } ?: -1
        val rightTurnRaw = safeCall { aidl.right_Turn_Signal } ?: -1
        val hazardRaw = safeCall { aidl.double_flash } ?: -1
        val headlightRaw = safeCall { aidl.headlight } ?: -1
        val driverBeltRaw = safeCall { aidl.main_Driving_Seat_Belt } ?: -1
        val passBeltRaw = safeCall { aidl.co_Pilot_Seat_Belt } ?: -1
        val washerRaw = safeCall { aidl.washingFluidWarning } ?: -1
        val reverseRaw = safeCall { aidl.carReverse } ?: -1
        val voltageWarnRaw = safeCall { aidl.voltageWarning } ?: -1
        val oilWarnRaw = safeCall { aidl.oilWarning } ?: -1

        if (mileageRaw > 0) {
            hasValidCanOdometer = true
        }

        val now = System.currentTimeMillis()
        if (rpmRaw > 0) {
            lastAidlRpmMs = now
        }
        val canUseDoorMask = doorMask >= 0 && (now - lastDoorCallbackMs > 2_000L)
        val canUsePolledTurns = (now - lastTurnCallbackMs > 1_200L)
        val vwTwFresh = (now - lastVwTwPacketMs) < 5_000L
        val hasFreshDirectRpm = ((now - lastRpm050bMs) < 3_000L) || ((now - lastVw41NonZeroRpmMs) < 3_000L)
        val hasFreshDirectSpeed = ((now - lastRpm050bMs) < 3_000L) || ((now - lastVw41NonZeroSpeedMs) < 3_000L)

        val effectiveVoltage = when {
            isValidFloat(voltageRaw) && voltageRaw > 0f -> voltageRaw
            isValidFloat(origVoltageRaw) && origVoltageRaw > 0f -> origVoltageRaw
            else -> -1f
        }

        updateReal { current ->
            val newAvgKmL = toKmPerLiter(avgFuelRaw, null) ?: current.avgFuelKmL
            val newInstKmL = toKmPerLiter(instFuelRaw, null) ?: current.instantFuelKmL

            val (leftT, rightT, hazardT) = if (canUsePolledTurns) {
                resolvePolledTurnSignals(
                    turnSignalRaw = turnSignalRaw,
                    leftTurnRaw = leftTurnRaw,
                    rightTurnRaw = rightTurnRaw,
                    hazardRaw = hazardRaw,
                    current = current
                )
            } else {
                Triple(current.leftTurnSignal, current.rightTurnSignal, current.hazardLights)
            }

            // NEVER discard live CarServiceAidl RPM/Speed just because 0x0501/0x41 odometer is active!
            val nextRpm = when {
                rpmRaw > 0 -> rpmRaw.coerceIn(0, 8500)
                rpmRaw == 0 && !hasFreshDirectRpm -> 0
                else -> current.rpm
            }
            val nextSpeed = when {
                speedRaw > 0 -> speedRaw.coerceIn(0, 260)
                speedRaw == 0 && !hasFreshDirectSpeed -> 0
                else -> current.speedKmh
            }
            val nextCoolant = if (waterRaw != null && (waterRaw != 0f || current.coolantTempC == 0)) {
                waterRaw.roundToInt().coerceIn(-39, 180)
            } else {
                current.coolantTempC
            }

            current.copy(
                speedKmh = nextSpeed,
                rpm = nextRpm,
                coolantTempC = nextCoolant,
                odometerKm = if (!vwTwFresh && mileageRaw > 0) {
                    mileageRaw.toDouble()
                } else if (!hasValidCanOdometer) {
                    fallbackOdometerKm
                } else {
                    current.odometerKm
                },
                isUsingOdometerFallback = !hasValidCanOdometer,
                ambientTempC = if (!vwTwFresh && ambientRaw != null && ambientRaw in -45f..80f) {
                    ambientRaw
                } else {
                    current.ambientTempC
                },
                oilTempC = if (oilTempRaw != null && oilTempRaw in -39f..220f && (oilTempRaw != 0f || current.oilTempC == null)) {
                    oilTempRaw
                } else {
                    current.oilTempC
                },
                batteryVoltage = if (!vwTwFresh && effectiveVoltage > 0f) effectiveVoltage else current.batteryVoltage,
                fuelLiters = if (!vwTwFresh && isValidFloat(fuelVolRaw) && fuelVolRaw >= 0f) fuelVolRaw else current.fuelLiters,
                rangeKm = if (rangeRaw >= 0) rangeRaw.toFloat() else current.rangeKm,
                avgFuelKmL = newAvgKmL,
                instantFuelKmL = newInstKmL,
                handbrakeEngaged = if (!vwTwFresh) {
                    when (handbrakeRaw) {
                        0 -> true
                        1 -> false
                        else -> current.handbrakeEngaged
                    }
                } else {
                    current.handbrakeEngaged
                },
                headlightsOn = if (headlightRaw == 0 || headlightRaw == 1) headlightRaw == 1 else current.headlightsOn,
                driverSeatbeltWarning = if (!vwTwFresh && (driverBeltRaw == 0 || driverBeltRaw == 1)) driverBeltRaw == 1 else current.driverSeatbeltWarning,
                passengerSeatbeltWarning = if (passBeltRaw == 0 || passBeltRaw == 1) passBeltRaw == 1 else current.passengerSeatbeltWarning,
                washingFluidWarning = if (!vwTwFresh && (washerRaw == 0 || washerRaw == 1)) washerRaw == 1 else current.washingFluidWarning,
                reverseGear = if (reverseRaw == 0 || reverseRaw == 1) reverseRaw == 1 else current.reverseGear,
                voltageWarning = if (!vwTwFresh && (voltageWarnRaw == 0 || voltageWarnRaw == 1)) voltageWarnRaw == 1 else current.voltageWarning,
                oilWarning = if (!vwTwFresh && (oilWarnRaw == 0 || oilWarnRaw == 1)) oilWarnRaw == 1 else current.oilWarning,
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

        _canDebugSummary.value = buildString {
            append(buildVwCanStatusPrefix("AIDL OK(cb=$callbackHits)"))
            append(" | spd=${speedArr?.contentToString()} rpm=$rpmRaw ")
            append("water=${waterArr?.contentToString()} oil=${oilTempArr?.contentToString()} odo=${mileageArr?.contentToString()} ")
            append("turn=$turnSignalRaw(L=$leftTurnRaw,R=$rightTurnRaw)")
            if (lastExpandKeys.isNotBlank()) append(" $lastExpandKeys")
        }
    }

    /**
     * Handles both `[value, unit]` and `[flag/unit, value]` array layouts returned by Topway TS10 AIDL getters.
     */
    private fun extractTopwayInt(arr: IntArray?): Int {
        if (arr == null || arr.isEmpty()) return -1
        val v0 = arr[0]
        if (arr.size >= 2 && (v0 == 0 || v0 == 1) && arr[1] > 1) {
            return arr[1]
        }
        return v0
    }

    /**
     * Decodes Topway `x0(id)` 3-element temperature arrays (`float[3]`):
     * - Water Temp (`id=12`): `[temp, -1/0, unitCode]`
     * - Ambient/Oil Temp (`id=13/14`): `[0f, temp, unitCode]`
     * Automatically converts °F -> °C when `unitCode == 2f`.
     */
    private fun extractTopwayTempC(arr: FloatArray?): Float? {
        if (arr == null || arr.isEmpty()) return null
        val v0 = arr[0]
        val v1 = if (arr.size >= 2) arr[1] else -1f
        val unitCode = if (arr.size >= 3) arr[2] else 1f
        val raw = when {
            isValidFloat(v0) && v0 != 0f && v0 in -45f..260f -> v0
            isValidFloat(v1) && v1 != 0f && v1 in -45f..260f -> v1
            isValidFloat(v0) && v0 == 0f && (!isValidFloat(v1) || v1 == 0f) -> 0f
            else -> return null
        }
        val tempC = if (unitCode == 2f) ((raw - 32f) * 5f / 9f) else raw
        return if (tempC in -45f..220f) tempC else null
    }

    private fun applyTurnSignalCode(code: Int) {
        updateReal {
            val leftCode = if (invertTurnSignals) 1 else 2
            val rightCode = if (invertTurnSignals) 2 else 1
            when (code) {
                leftCode -> it.copy(leftTurnSignal = true, rightTurnSignal = false, hazardLights = false)
                rightCode -> it.copy(leftTurnSignal = false, rightTurnSignal = true, hazardLights = false)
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
            val leftCode = if (invertTurnSignals) 1 else 2
            val rightCode = if (invertTurnSignals) 2 else 1
            return when (turnSignalRaw) {
                leftCode -> Triple(true, false, false)
                rightCode -> Triple(false, true, false)
                3 -> Triple(true, true, true)
                else -> Triple(false, false, false)
            }
        }
        val hazard = if (hazardRaw == 0 || hazardRaw == 1) hazardRaw == 1 else current.hazardLights
        if (hazard) return Triple(true, true, true)

        val rawLeft = if (leftTurnRaw == 0 || leftTurnRaw == 1) leftTurnRaw == 1 else current.leftTurnSignal
        val rawRight = if (rightTurnRaw == 0 || rightTurnRaw == 1) rightTurnRaw == 1 else current.rightTurnSignal
        return if (invertTurnSignals) Triple(rawRight, rawLeft, false) else Triple(rawLeft, rawRight, false)
    }

    private inline fun <T> safeCall(block: () -> T): T? {
        return try {
            block()
        } catch (_: Throwable) {
            null
        }
    }

    private fun isValidFloat(value: Float): Boolean {
        return !value.isNaN() && !value.isInfinite() && value != -1f
    }

    private fun toKmPerLiter(rawValue: Float, unit: String?): Float? {
        if (!isValidFloat(rawValue) || rawValue <= 0.1f) return null
        val u = unit?.lowercase().orEmpty()
        val kmL = if (u.contains("km/l")) rawValue else (100f / rawValue)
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
