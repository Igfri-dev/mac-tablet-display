# Benchmarks de vídeo

## Conexiones en v0.3.6

El Mac mini M4 capturó una pantalla virtual de 1920 × 1200 a 120 Hz. El paquete del servidor instalado conservaba la versión 0.3.0. La Galaxy Tab S8 Ultra con Android 16 y el visor v0.3.6 reprodujo el vídeo H.264 en el modo estándar. Usamos un patrón de movimiento a pantalla completa, con dos ventanas de 12 segundos por conexión. El patrón se mantuvo cerca de 120 actualizaciones por segundo.

- **USB-C**. Vídeo por `adb reverse` con el Wi-Fi de la tablet apagado. El enlace USB negoció 480 Mb/s.
- **Wi-Fi del router**. La tablet se conectó por Wi‑Fi 6 (802.11ax) en 5 GHz, canal 44. El Mac se conectó al router por Ethernet.
- **Wi-Fi directo**. El Mac mantuvo Internet por Ethernet y creó el punto de acceso con su radio Wi‑Fi 6E integrada. La tablet se conectó por Wi‑Fi 6 (802.11ax) en 5 GHz, canal 36. [Especificaciones del Mac mini M4](https://support.apple.com/es-es/121555)

El gráfico de FPS usa el promedio de las dos pruebas y muestra ambos valores como puntos. El gráfico de presentación usa el promedio de las medianas y el promedio de los p95 de las dos pruebas. Ese tramo empieza cuando el visor entrega el cuadro a MediaCodec y termina en SurfaceFlinger. Para medir el enlace por Wi-Fi usamos 55 pings de la tablet al Mac por prueba durante el streaming y calculamos los percentiles de ambas series juntas. Por USB, `adb reverse` transporta TCP y el ping a localhost solo mediría el bucle local de Android.

Los [resultados por prueba](docs/rendimiento/v0.3.6.json) incluyen FPS, intervalos entre cuadros, percentiles de presentación y ping. Para repetir la prueba de vídeo, deja la sesión visible en modo estándar y ejecuta dos veces por conexión el siguiente comando.

```bash
python3 scripts/measure-video.py --serial SERIAL --seconds 12 --pattern full-screen --json /tmp/mactablet-muestra.json
```

Para repetir la medición de red inalámbrica, ejecuta `adb -s SERIAL shell ping -c 55 -i 0.2 IP_DEL_MAC` durante cada prueba.

## Mediciones anteriores

Los gráficos de **v0.3.4** registran el [rendimiento general](docs/rendimiento/resumen-rendimiento.png), las [etapas de vídeo](docs/rendimiento/etapas-video.png) y las [etapas de los controles](docs/rendimiento/etapas-input.png) con una animación ligera. Se conservan como referencia de esa versión.

### Comparación de los visores Android por USB

Medición del 11 de diciembre de 2026. Mac mini M4, servidor Audio 0.3.0, Galaxy Tab S8 Ultra con Android 16, pantalla virtual del Mac de 1920 × 1200 a 120 Hz y monitores físicos conectados. Android registró un periodo de panel de 8,33 ms. La salida Galaxy Tab estaba disponible y conservamos la salida de sonido habitual del Mac.

Una animación de diez segundos midió el ritmo efectivo de la fuente de prueba, los cuadros presentados y el tramo desde que el visor entrega el cuadro a MediaCodec hasta la presentación registrada por SurfaceFlinger.

| Visor | Actualizaciones del patrón | FPS presentados | Android p50 | Android p95 | Android p99 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 0.3.0 | 59,9 Hz | 35,71 | 23,05 ms | 39,03 ms | 63,74 ms |
| 0.3.1 | 60,0 Hz | 34,15 | 20,93 ms | 32,94 ms | 59,32 ms |

Una animación independiente de Core Animation produjo dos muestras adicionales en 0.3.1 de 54,59 y 57,19 FPS. Sus medianas del tramo Android fueron de 25,37 y 25,14 ms. La carga animada y la frecuencia efectiva de la fuente afectan el resultado. La comparación controlada tiene una sola muestra por versión y no permite atribuir una mejora de FPS ni extrapolar un tiempo extremo a extremo.

### Repetir la prueba con la animación ligera

1. Conecta el visor Audio por USB y activa **Usar pantalla virtual de hasta 120 Hz** en el Mac.
2. Confirma que la imagen del visor está visible. Localiza el serial con `adb devices`.
3. Ejecuta el medidor desde la raíz del proyecto. Si adb está instalado con Android Studio, añade `--adb "$HOME/Library/Android/sdk/platform-tools/adb"`.

```bash
python3 scripts/measure-video.py --serial SERIAL --seconds 10 --json /tmp/mactablet-muestra.json
```

El medidor compila un patrón de movimiento con Xcode, lo abre en la pantalla virtual y consulta los timestamps de la capa de vídeo. Exporta min, p50, p95, p99, máximo, intervalos entre cuadros y timestamps monotónicos de Android. `--display` permite medir otra pantalla seleccionada en el servidor.

### Alcance de esa comparación

El segmento medido empieza a la entrada de MediaCodec. Faltan los tiempos desde el cambio de imagen en el Mac hasta la entrada en el decodificador y desde la presentación del compositor hasta el panel. El intervalo de 8,33 ms identifica el ritmo del panel durante la prueba. La fuente del patrón se actualizó a 60 Hz en esta configuración de macOS con monitores.
