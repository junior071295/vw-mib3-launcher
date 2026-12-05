# VW MIB3 Launcher (Topway TS10)

Home Launcher automotriz en **Kotlin + Jetpack Compose** inspirado en **VW MIB3 / GTI OEM**, diseñado para pantallas horizontales **Topway TS10** (`1280×800`, `160 dpi`, Android 10 / API 29).

## Características principales

- **Estética VW MIB3 / GTI OEM**: Fondo `#080808` con matriz de puntos `#1A1A1A`, resplandor carmesí (`#D50000`) reactivo a música mediante `Visualizer` API (con animación de respiración automática para Bluetooth/ZLink), paneles translúcidos negro piano (`#121212` @ 85%) con esquinas afiladas (`6dp`) y dock inferior plano (`0dp`).
- **Integración CAN Bus Topway TS10 (AIDL Real)**: Enlace explícito a `com.tw.carinfoservice` (`com.tw.carinfoservice.CarService.Bind`) con `CarServiceAidl.aidl` y `CarServiceCallBack.aidl`, respaldo automático de odómetro (`km/h × dt` sobre odómetro base en DataStore si el decodificador devuelve `-1` o `0`) y **Modo Simulador** completo en Ajustes.
- **Clúster y Navegación en Vivo**:
  - `NotificationListenerService` para leer maniobras, distancia, calle, ETA y destino en tiempo real desde **Google Maps** y **Waze** (con modo simulación cuando no hay ruta).
  - Pestaña **Clúster** con voltaje de batería, combustible restante, consumo promedio/instantáneo, temperatura de aceite/agua y testigos visuales.
- **Ahora Suena + Carátulas Animadas Solo Wi-Fi**:
  - Control de reproducción conectado a `MediaSessionManager`.
  - Caché en Room (`TrackCacheEntity`) + `CoroutineWorker` de WorkManager restringido estrictamente a `NetworkType.UNMETERED` (solo Wi-Fi) para descargar portadas animadas `.mp4` y reproducirlas en bucle silencioso con **Media3 / ExoPlayer**.
- **Servicios y Mantenimiento**: Registro táctil rápido en Room con envío HTTP POST (Retrofit) a un servidor local configurable (`POST /api/maintenance`).
- **Compilación automática en GitHub Actions**: Cada push a `main` compila `app/build/outputs/apk/debug/app-debug.apk` y lo publica como Artifact descargable.

## Personalizar el render del vehículo (`gol_sedan_red`)

El proyecto incluye una silueta vectorial OEM en [`app/src/main/res/drawable/gol_sedan_red.xml`](app/src/main/res/drawable/gol_sedan_red.xml) para compilar sin errores desde el primer build.
Si deseas sustituirla por un PNG personalizado en alta resolución:
1. Elimina `app/src/main/res/drawable/gol_sedan_red.xml`.
2. Coloca tu imagen en `app/src/main/res/drawable-nodpi/gol_sedan_red.png`.

## Compilación local

```bash
./gradlew assembleDebug
```
