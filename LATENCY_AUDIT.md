# Auditoría de latencia

Mac Tablet Display Audio 0.3.0 en macOS y visor Android 0.3.1. El banco disponible es un Mac mini M4 y una Galaxy Tab S8 Ultra conectados por USB, con la pantalla virtual del Mac configurada a 1920 × 1200 y 120 Hz. Los monitores físicos permanecieron conectados durante estas mediciones.

## Ruta de vídeo

| Etapa | Implementación | Esperas y copias |
| --- | --- | --- |
| Pantalla virtual | Auxiliar `virtual-display` con la API privada `CGVirtualDisplay`. El Mac verifica el modo activo de 1920 × 1200 a 120 Hz. | WindowServer marca el ritmo efectivo de las actualizaciones. Una pantalla a 120 Hz permite un intervalo de 8,33 ms y una carga puede producir cambios con menor frecuencia. |
| Captura | ScreenCaptureKit con intervalo mínimo de 1/120 s, NV12, cursor incluido y cola de cuatro superficies. Procesa muestras con estado `complete`. | Entrega el `CVPixelBuffer` a VideoToolbox sin conversión explícita RGB en la app. La cola de ScreenCaptureKit también depende de las superficies retenidas. |
| Codificación | VideoToolbox H.264 con aceleración por hardware obligatoria, control de tasa de baja latencia, `RealTime` y reordenamiento desactivado. La inicialización verifica los resultados de la API. | Hasta dos cuadros en vuelo. Cuando el codificador está ocupado, la siguiente captura reemplaza la referencia al cuadro pendiente. La salida comprimida se copia para convertir los NAL a Annex B. La misma cola serie escribe en el pipe. |
| Cable USB | TLS 1.3 sobre TCP a través de `adb reverse`, con mensajes de longitud prefijada. El bridge usa TCP_NODELAY por defecto en Go. Android lo solicita en su socket. | Pipe local, historial de ocho cuadros, cuatro créditos de vídeo y búferes de TLS, TCP y adb. El audio PCM estéreo viaja por la misma conexión. Una escritura lenta puede retrasar ambas clases de paquete. |
| Android | H.264 asíncrono en MediaCodec. En la Galaxy Tab se observó `c2.qti.avc.decoder`. La app solicita `KEY_LOW_LATENCY`, copia el acceso comprimido al búfer de entrada y entrega la salida a SurfaceView. | La aplicación conserva hasta cuatro cuadros pendientes de entrada. MediaCodec, BufferQueue y SurfaceFlinger tienen sus propias colas. En el panel se observó un intervalo de 8,33 ms. |

El bridge conserva las referencias H.264 y solicita un cuadro clave si el lector se retrasa más allá del historial. Audio y vídeo tienen sus propios historiales y comparten el socket. El teclado y el puntero usan mensajes separados en sentido inverso.

## Hallazgos y cambios

- El visor anterior devolvía crédito al recibir la salida del decodificador. Si el hardware retenía el último cuadro de un escritorio quieto, el bridge podía cerrar la sesión tras cinco segundos sin crédito. Reprodujimos un cierre en primer plano con la superficie destruida después de la desconexión. La salida Core Audio se retiraba al terminar esa sesión.
- La versión 0.3.1 devuelve crédito cuando MediaCodec admite un cuadro original. Las copias locales que ayudan al arranque en un escritorio estático quedan fuera del recuento. El bridge sigue limitando los cuadros sin crédito y el visor conserva su cola de entrada acotada.
- La app reanuda la sesión al regresar a primer plano y reintenta hasta cinco veces tras una interrupción recuperable. Un cierre manual limpia el destino de conexión.
- Android captura el puntero del mouse y reenvía sus deltas al escritorio remoto. La posición del Mac se limita a los bordes del área de vídeo.

## Límites de la medición

La herramienta actual mide FPS de presentación y calcula la diferencia entre la entrada a MediaCodec y la presentación reportada por SurfaceFlinger. Ambos tiempos pertenecen al reloj de Android. El timestamp de presentación del búfer de MediaCodec proviene de la entrada al códec en esta implementación. [Documentación de MediaCodec](https://developer.android.com/reference/android/media/MediaCodec#using-an-output-surface)

El resultado cubre la cola del decodificador, la decodificación y la presentación del compositor. Para medir desde el Mac hacen falta identificadores comunes por cuadro, estimación del desfase entre relojes y una medición óptica separada para validar el tiempo hasta el panel. La velocidad negociada del enlace, el tiempo de transporte, los descartes por etapa y el funcionamiento sin monitores requieren pruebas propias. La estimación histórica de unos 90 ms usó un método diferente y queda fuera de la comparación directa.

Consulta el procedimiento y los resultados en [LATENCY_BENCHMARKS.md](LATENCY_BENCHMARKS.md).
