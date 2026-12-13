# Trabajo de optimización

## Versión Android 0.3.1

Los créditos de vídeo vuelven cuando un acceso H.264 original entra en un búfer de MediaCodec. El puente puede seguir enviando cuando el hardware difiere la presentación de un cuadro. El cambio conserva el límite del puente y permite recuperarse con un cuadro clave si el visor se retrasa. Se validó la compatibilidad con el mismo servidor Mac Audio 0.3.0.

La ruta de audio permanecerá publicada mientras el visor siga conectado y esté habilitada la casilla de audio en el servidor. Se verificó un tono de prueba de 823 Hz dentro del flujo PCM estéreo de 48 kHz. El visor físico con la conexión USB activa también informó un AudioTrack en reproducción. Dirigir otras apps a Galaxy Tab requiere seleccionar esa salida en Sonido.

Una muestra dinámica con la misma carga de prueba por versión dio medianas del tramo Android de 23,05 y 20,93 ms. La variación de FPS entre cargas y el coste de la captura y del transporte requieren más muestras para comparar rendimiento. El procedimiento está en [LATENCY_BENCHMARKS.md](LATENCY_BENCHMARKS.md).

## Trabajo pendiente de medición

Para aislar el tramo hasta Android hacen falta identificadores de cuadro, tiempos monotónicos de ScreenCaptureKit, VideoToolbox y el bridge, y un intercambio de reloj con incertidumbre registrada. El siguiente conjunto de pruebas puede separar las rutas a 60 y 120 Hz, con y sin monitores, usando la misma animación y el mismo cable y puerto.

Las alternativas de códec y transporte siguen como experimentos. Se pueden comparar después de medir los costes por etapa. Por ejemplo, NV12 a 1920 × 1200 y 120 FPS requiere unos 415 MB/s de datos antes del protocolo y del overhead USB. Una medición de throughput real permite decidir si probar resoluciones menores, HEVC de baja latencia u otra ruta USB. Una medición óptica es necesaria para validar el objetivo experimental de 10 ms hasta el panel.
