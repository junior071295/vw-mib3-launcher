package com.vw.mib3.launcher.data.can

/**
 * Live vehicle telemetry model fed directly by TopwayCanRepository (AIDL callbacks + 250ms polling).
 * Neutral zero defaults ensure no fake static mockup values appear before live CAN data arrives.
 */
data class CarTelemetryState(
    val isConnected: Boolean = false,
    val isSimulatorMode: Boolean = false,

    // Speed, RPM & Odometers
    val speedKmh: Int = 0,
    val rpm: Int = 0,
    val odometerKm: Double = 0.0,
    val odometerUnit: String = "km",
    val isUsingOdometerFallback: Boolean = true,
    val tripKm: Double = 0.0,
    val rangeKm: Float = 0f,
    val drivingTimeMinutes: Int = 0,
    val gear: Int = 0,

    // Temperatures
    val coolantTempC: Int = 0,
    val coolantTempUnit: String = "°C",
    val ambientTempC: Float? = null,
    val ambientTempUnit: String = "°C",
    val oilTempC: Float? = null,

    // Fuel & Battery (fuel economy normalized to km/L)
    val batteryVoltage: Float = 0f,
    val batteryVoltageUnit: String = "V",
    val voltageWarning: Boolean = false,
    val fuelLiters: Float = 0f,
    val fuelUnit: String = "L",
    val oilWarning: Boolean = false,
    val avgFuelKmL: Float = 0f,
    val instantFuelKmL: Float = 0f,

    // Doors (VW Gol Sedan: 4 doors + trunk)
    val leftFrontDoorOpen: Boolean = false,
    val rightFrontDoorOpen: Boolean = false,
    val leftRearDoorOpen: Boolean = false,
    val rightRearDoorOpen: Boolean = false,
    val backDoorOpen: Boolean = false,

    // Telltales / Safety & Lighting
    val handbrakeEngaged: Boolean = false,
    val driverSeatbeltWarning: Boolean = false,
    val passengerSeatbeltWarning: Boolean = false,
    val headlightsOn: Boolean = false,
    val leftTurnSignal: Boolean = false,
    val rightTurnSignal: Boolean = false,
    val hazardLights: Boolean = false,
    val reverseGear: Boolean = false,
    val washingFluidWarning: Boolean = false
) {
    val anyDoorOpen: Boolean
        get() = leftFrontDoorOpen || rightFrontDoorOpen || leftRearDoorOpen || rightRearDoorOpen || backDoorOpen

    val anySeatbeltWarning: Boolean
        get() = driverSeatbeltWarning || passengerSeatbeltWarning
}
