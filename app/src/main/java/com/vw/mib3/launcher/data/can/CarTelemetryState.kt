package com.vw.mib3.launcher.data.can

data class CarTelemetryState(
    val isConnected: Boolean = false,
    val isSimulatorMode: Boolean = false,

    // Speed, RPM & Odometer
    val speedKmh: Int = 0,
    val engineRpm: Int = 0,
    val totalMileageKm: Double = 48200.0,
    val totalMileageUnit: String = "km",
    val isUsingOdometerFallback: Boolean = true,
    val rangeKm: Float = 420f,
    val drivenDistanceKm: Int = 18,
    val drivingTimeMinutes: Int = 24,
    val gear: Int = 0, // 0=P, 1=R, 2=N, 3=D, etc.

    // Temperatures
    val waterTempC: Int = 90,
    val waterTempUnit: String = "°C",
    val ambientTempC: Float? = null,
    val ambientTempUnit: String = "°C",
    val oilTempC: Float = 92f,

    // Fuel & Battery
    val batteryVoltage: Float = 14.1f,
    val batteryVoltageUnit: String = "V",
    val voltageWarning: Boolean = false,
    val fuelVolumeLiters: Float = 38.5f,
    val fuelVolumeUnit: String = "L",
    val oilWarning: Boolean = false,
    val avgFuelConsumption: Float = 6.8f,
    val tripAvgFuelConsumption: Float = 6.4f,
    val instantFuelConsumption: Float = 5.2f,
    val fuelConsumptionUnit: String = "L/100km",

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
}
