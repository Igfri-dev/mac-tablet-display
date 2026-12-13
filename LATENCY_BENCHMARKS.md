# Benchmarks de vídeo por USB

Medición del 11 de diciembre de 2026. Mac mini M4, servidor Audio 0.3.0, Galaxy Tab S8 Ultra con Android 16, pantalla virtual del Mac de 1920 × 1200 a 120 Hz y monitores físicos conectados. Android registró un periodo de panel de 8,33 ms. La salida Galaxy Tab estaba disponible y conservamos la salida de sonido habitual del Mac.

## Comparación de los visores Android

Una animación de diez segundos midió el ritmo efectivo de la fuente de prueba, los cuadros presentados y el tramo desde que el visor entrega el cuadro a MediaCodec hasta la presentación registrada por SurfaceFlinger.

| Visor | Actualizaciones del patrón | FPS presentados | Android p50 | Android p95 | Android p99 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 0.3.0 | 59,9 Hz | 35,71 | 23,05 ms | 39,03 ms | 63,74 ms |
| 0.3.1 | 60,0 Hz | 34,15 | 20,93 ms | 32,94 ms | 59,32 ms |

Una animación independiente de Core Animation produjo dos muestras adicionales en 0.3.1 de 54,59 y 57,19 FPS. Sus medianas del tramo Android fueron de 25,37 y 25,14 ms. La carga animada y la frecuencia efectiva de la fuente afectan el resultado. La comparación controlada tiene una sola muestra por versión y no permite atribuir una mejora de FPS ni extrapolar un tiempo extremo a extremo.

## Repetir la prueba

1. Conecta el visor Audio por USB y activa **Usar pantalla virtual de hasta 120 Hz** en el Mac.
2. Confirma que la imagen del visor está visible. Localiza el serial con `adb devices`.
3. Ejecuta el medidor desde la raíz del proyecto. Si adb está instalado con Android Studio, añade `--adb "$HOME/Library/Android/sdk/platform-tools/adb"`.

```bash
python3 scripts/measure-video.py --serial SERIAL --seconds 10 --json /tmp/mactablet-muestra.json
```

El medidor compila un patrón de movimiento con Xcode, lo abre en la pantalla virtual y consulta los timestamps de la capa de vídeo. Exporta min, p50, p95, p99, máximo, intervalos entre cuadros y timestamps monotónicos de Android. `--display` permite medir otra pantalla seleccionada en el servidor.

## Alcance

El segmento medido empieza a la entrada de MediaCodec. Faltan los tiempos desde el cambio de imagen en el Mac hasta la entrada en el decodificador y desde la presentación del compositor hasta el panel. El intervalo de 8,33 ms identifica el ritmo del panel durante la prueba. La fuente del patrón se actualizó a 60 Hz en esta configuración de macOS con monitores.
