package com.vw.mib3.launcher.data.network

import com.google.gson.annotations.SerializedName
import okhttp3.OkHttpClient
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.POST
import java.util.concurrent.TimeUnit

data class MaintenancePayload(
    @SerializedName("vehicle") val vehicle: String = "VW Gol Sedan",
    @SerializedName("service_type") val serviceType: String,
    @SerializedName("odometer_km") val odometerKm: Int,
    @SerializedName("timestamp_ms") val timestampMs: Long,
    @SerializedName("notes") val notes: String = ""
)

interface MaintenanceApiService {
    @POST("api/maintenance")
    suspend fun postMaintenance(@Body payload: MaintenancePayload): Response<Unit>
}

object MaintenanceApiFactory {
    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    fun create(baseUrl: String): MaintenanceApiService {
        val sanitized = baseUrl.trim().let { raw ->
            val withScheme = if (raw.startsWith("http://") || raw.startsWith("https://")) {
                raw
            } else {
                "http://$raw"
            }
            if (withScheme.endsWith("/")) withScheme else "$withScheme/"
        }

        return Retrofit.Builder()
            .baseUrl(sanitized)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(MaintenanceApiService::class.java)
    }
}
