# Mac Tablet Display Audio

Usa una tablet Android como pantalla remota de tu Mac por Wi‑Fi o USB‑C. El Mac envía vídeo y audio, y el visor a pantalla completa devuelve los eventos de teclado, mouse y tacto. El equipo de prueba es un Mac mini M4 con una Galaxy Tab S8 Ultra.

Desde v0.3.7, puedes [desbloquear FileVault e iniciar sesión desde la tablet](#desbloquear-filevault-desde-el-visor) para usar el Mac sin monitor ni teclado físico después de un reinicio.

## Descargas

Descarga el ZIP para Mac con Apple silicon y el APK del visor en [GitHub Releases](https://github.com/Igfri-dev/mac-tablet-display/releases/latest). El servidor requiere macOS 14.2 o posterior y el visor Android 12 o posterior. El ZIP de la publicación lleva una firma local ad hoc. macOS puede pedir aprobación para abrirlo. [Guía de Apple sobre Gatekeeper](https://support.apple.com/es-es/102445)

## Preparar el Mac

1. Descomprime el ZIP y mueve **Mac Tablet Display Audio** a Aplicaciones. Para compilar desde el código, instala Xcode o sus herramientas de línea de comandos y Go 1.23 o posterior. Ejecuta `./mac/build.sh` desde la raíz. El ZIP queda en `dist/`.
2. Abre la app. Pulsa **Permiso de pantalla** y activa la app en **Ajustes del Sistema → Privacidad y seguridad → Grabación de pantalla**. Cierra y vuelve a abrir la app cuando macOS lo solicite.
3. Pulsa **Permiso de accesibilidad** y habilita la app en **Accesibilidad**. Si macOS solicita permiso de red local o el firewall pregunta por conexiones entrantes, concédelo para usar la conexión por red.
4. Inicia el servidor. Pulsa **Mostrar código** para copiar o transcribir el código a tu tablet por un medio privado. El código se conserva entre reinicios y autoriza tanto la captura como el control. La app Android lo guarda en su almacenamiento privado al conectarse.
5. Para volver a conectar después de iniciar sesión, activa **Abrir al iniciar sesión** y confirma que macOS muestra la app en sus ítems de inicio. La primera configuración requiere acceso a una sesión gráfica del Mac.

### Uso sin monitor

La app captura la pantalla principal de macOS cuando hay un monitor. Si inicias el servidor sin monitor, crea una pantalla virtual de hasta 120 Hz. También puedes activar **Usar pantalla virtual de hasta 120 Hz** con un monitor conectado. La pantalla virtual funciona como escritorio extendido. Cambiar de pantalla reinicia el servidor, y puedes reconectar con el código guardado.

La pantalla virtual usa una interfaz no pública de CoreGraphics y su disponibilidad depende de macOS. Si la creación falla, puedes dejar conectado un adaptador **HDMI dummy** y usarlo como pantalla principal. El servidor requiere una sesión iniciada y accesible en el Mac. Una suspensión manual interrumpe la sesión.

### Desbloquear FileVault desde el visor

El desbloqueo remoto requiere un Mac con **Apple silicon, macOS 26 o posterior y FileVault activo**. El visor desbloquea el disco por SSH, abre la pantalla de inicio de sesión si macOS la solicita y luego conecta con el servidor de vídeo. [Guía de Apple sobre FileVault](https://support.apple.com/es-es/guide/deployment/dep82064ec40/web)

#### Configuración inicial

1. Conecta el Mac por **Ethernet al router** y la tablet al **Wi‑Fi del mismo router**. Usa esa red durante el arranque. El punto de acceso Wi‑Fi creado por el Mac estará disponible cuando macOS termine de arrancar.
2. En el Mac, abre **Ajustes del Sistema → General → Compartir**. Activa **Inicio de sesión remoto** y **Compartir pantalla**, selecciona **Solo estos usuarios** y añade tu cuenta en ambos servicios. La cuenta debe poder desbloquear FileVault. Deja desactivada la opción de contraseña VNC genérica. [Opciones de Compartir pantalla](https://support.apple.com/es-es/guide/mac-help/-mh11848/mac)
3. Abre Mac Tablet Display en el Mac, activa **Abrir al iniciar sesión** y conecta el visor al menos una vez con el código de emparejamiento. Así quedan guardados el puerto de vídeo y el código.
4. En la app del Mac, pulsa **Huella SSH** y transfiere la huella pública a la tablet. También puedes consultarla en el Mac con `ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub`. En el visor usarás la **IP del Mac por Ethernet**, el **nombre corto de tu cuenta** y la **huella SHA256** obtenida del Mac.

#### Después de encender o reiniciar el Mac

1. En la tablet, pulsa **Desbloquear FileVault**. Completa los datos de conexión si es la primera vez, escribe la contraseña de tu cuenta del Mac y pulsa **Desbloquear**.
2. El visor verifica la huella SSH, desbloquea FileVault y espera hasta 12 segundos al servidor de vídeo. Si el escritorio necesita que inicies sesión, aparece **Iniciar sesión en el Mac**. Escribe tu contraseña y pulsa **Conectar pantalla**. También puedes acceder a este paso desde **Pantalla de inicio** en el formulario de FileVault.
3. Si se muestra la pantalla de inicio de macOS, selecciona tu cuenta o toca el campo de contraseña. Pulsa **Teclado**, escribe la contraseña y selecciona **Enviar y pulsar Intro**.
4. Una vez iniciada la sesión, la app del Mac arranca el servidor. El visor pasa automáticamente al escritorio, incluida la pantalla virtual si el Mac está sin monitor.

La pantalla de inicio, los toques y el teclado viajan por el túnel SSH. El visor guarda la IP, el usuario y la huella verificada. La contraseña se usa durante cada intento y se descarta. El flujo completo se probó tras reiniciar un Mac mini M4 sin monitor, desde una Galaxy Tab S8 Ultra y con el Mac conectado por Ethernet.

## Instalar en la tablet

Instala el APK de depuración de la publicación. También puedes compilarlo desde el código con JDK 17, Android SDK 35 y Build Tools 35.0.0.

```bash
cd android
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Wi-Fi o Ethernet

Conecta la tablet y el Mac a una red donde puedan alcanzarse. En la tablet, introduce la IP del Mac que aparece en la aplicación, el puerto **47774** y el código. Pulsa **Conectar por red**. Si el Mac está por Ethernet y la tablet por Wi‑Fi, pueden conectarse igualmente cuando pertenecen a la misma red.

### Wi-Fi directo desde el Mac

El Mac puede mantener Internet por Ethernet y crear su propio punto de acceso Wi‑Fi para la tablet. El vídeo, el audio y los controles viajan entre ambos por ese enlace local.

1. Conecta el Mac por Ethernet. En **Ajustes del Sistema → General → Compartir → Compartir Internet**, elige **Ethernet** como origen y **Wi‑Fi** como destino.
2. En **Opciones de Wi‑Fi**, elige un nombre y una contraseña para la red. Selecciona un canal de **5 GHz** si macOS lo ofrece. Las pruebas de esta versión usaron el **canal 36**.
3. Activa **Compartir Internet** y conecta la tablet a la red nueva.
4. En el visor, elige **Conectar por red** e introduce la dirección del Mac en esa red, el puerto **47774** y el mismo código. Si el servidor muestra varias IP, usa la puerta de enlace que indica la tablet en los detalles de la red. En el equipo de prueba fue `192.168.2.1`.

[Guía de macOS para compartir Internet](https://support.apple.com/es-es/guide/mac-help/mchlp1540/mac)

### USB-C

1. Usa un cable USB-C con datos. Instala **Android Platform Tools** en el Mac y activa **Depuración USB** en las opciones de desarrollador de la tablet.
2. Conecta la tablet y acepta el aviso para autorizar ese Mac. Comprueba que `adb -d get-state` responde `device`.
3. Activa **Preparar USB automáticamente con adb** en la aplicación de macOS, o ejecuta este comando al conectar el cable.

   ```bash
   adb -d reverse tcp:47774 tcp:47774
   ```

   Para preparar USB automáticamente, la app busca `adb` en las rutas habituales de Homebrew y Android Studio. Si tienes varios equipos físicos conectados, usa `adb -s SERIAL reverse tcp:47774 tcp:47774`.
4. Introduce el mismo código en el visor y pulsa **Conectar por USB**. El visor usa el túnel al puerto local de la tablet. Puedes apagar el Wi‑Fi de la tablet para comprobar que el vídeo viaja por el cable.

### Fuera de casa

Configura una VPN como Tailscale o WireGuard de modo que la tablet alcance al Mac. Conecta ambos a la VPN, introduce la **IP del Mac en la VPN** en la tablet y usa **Conectar por red**. El Mac debe seguir encendido y con el servidor activo. La aplicación usa TLS 1.3, verifica el certificado del Mac con la huella del código y admite un visor autenticado a la vez. La configuración está pensada para una red local o privada.

### Bluetooth

Si el Mac y la tablet tienen disponible un perfil de red **Bluetooth PAN** y el sistema asigna direcciones IP alcanzables entre ambos, puedes introducir la IP del Mac de esa interfaz en **Conectar por red**. PAN es opcional y depende de lo que expongan macOS y One UI. El emparejamiento Bluetooth normal no establece un enlace de vídeo. Wi‑Fi y USB-C son los modos previstos para el uso habitual.

## Audio en la tablet

1. Abre **Mac Tablet Display Audio** en la Mac y en Android. Si usas USB, activa **Preparar USB automáticamente con adb** en la Mac o aplica el túnel del puerto 47774.
2. Conecta el visor. Deja la casilla **Ofrecer salida de audio Galaxy Tab** activa en el servidor y acepta el permiso de audio del sistema de macOS cuando aparezca.
3. En la Mac, abre **Ajustes del Sistema → Sonido → Salida** y elige **Galaxy Tab (Mac Tablet Display)**. El sonido se reproduce por la salida multimedia de Android.
4. Desconecta el visor o desmarca la casilla para retirar la salida. Si la salida Galaxy Tab era la seleccionada, la app restaura la salida previa cuando sigue disponible.

La salida se publica con Core Audio mientras el visor está conectado. El audio viaja como PCM estéreo por la misma conexión TLS del vídeo. El volumen se regula en Android.

## Controles y alcance

- **Teclado físico**. Se reenvían teclas al Mac, con Mayúsculas, Opción, Control, Cmd cuando Android entrega la tecla Meta, flechas y funciones comunes. Usa en macOS una distribución de teclado que corresponda al teclado físico. Android puede reservar ciertos atajos del sistema.
- **Mouse físico**. El visor captura el puntero cuando mueves el mouse sobre el escritorio remoto. Al llegar arriba o abajo puedes usar el menú y el Dock del Mac. Usa **Ctrl + Alt + Esc** o **Atrás** para desconectar.
- **Tacto**. Toca para hacer clic. Arrastra con un dedo para mover objetos o seleccionar. Desliza con dos dedos para desplazar.
- **S Pen**. Mueve el cursor al acercar el lápiz, toca para hacer clic y arrastra para dibujar donde la app de macOS acepte un mouse. Si Android entrega el botón del lápiz como botón secundario durante el toque, se envía clic derecho. macOS recibe eventos de puntero, con presión de mouse cuando está disponible. El lápiz no se enumera como tableta gráfica nativa y las apps de dibujo pueden ignorar la presión. La inclinación y los gestos aéreos quedan fuera de esta versión.
- **Vídeo**. Captura la pantalla principal a su resolución nativa, hasta 2960 × 1848 píxeles en horizontal o 1848 × 2960 en vertical. El vídeo conserva la proporción y se envía en H.264 por hardware a un máximo de 120 cuadros por segundo, según la frecuencia de la pantalla de origen y el rendimiento de la conexión y del visor. El servidor limita a cuatro los cuadros enviados que el decodificador del visor aún no ha aceptado y reanuda desde un cuadro clave si se agota el historial. Si cambias a otra app, el visor pausa la sesión y vuelve a conectar al regresar.
- **Priorizar fluidez de vídeo**. En Android 15 o posterior, activa esta opción antes de conectar para enviar los cuadros decodificados directamente al compositor. Puede aumentar los FPS en escenas de mucho movimiento a cambio de unos milisegundos de latencia. Si la presentación directa falla, el visor vuelve al modo estándar.

Para invalidar un código, detén el servidor, elimina el archivo `~/Library/Application Support/MacTabletDisplay/identity.json` y vuelve a iniciarlo. Eso genera un código nuevo que debes introducir en la tablet. Hazlo también si compartiste el código por error.

## Mediciones de rendimiento

Mediciones con el visor Android **v0.3.6** en modo estándar, un Mac mini M4 y una Galaxy Tab S8 Ultra con Android 16. La pantalla virtual estaba a **1920 × 1200 y 120 Hz**. Para cada conexión se hicieron dos pruebas de 12 segundos con movimiento a pantalla completa. El cable negoció a **480 Mb/s**.

Ambos enlaces inalámbricos usaron **Wi‑Fi 6 (802.11ax) en 5 GHz**. En la prueba del router, la tablet usó el canal 44 y el Mac se conectó al router por Ethernet. En la prueba de Wi‑Fi directo, el Mac creó el punto de acceso en el canal 36 con su radio integrada, que admite Wi‑Fi 6E. [Especificaciones del Mac mini M4](https://support.apple.com/es-es/121555)

| Conexión | FPS promedio | Presentación en Android p50 / p95 | Ping p50 / p95 |
| --- | ---: | ---: | ---: |
| USB-C | 72,7 | 19,7 / 25,7 ms | — |
| Wi‑Fi del router, canal 44 | 88,4 | 19,2 / 24,2 ms | 12,1 / 22,2 ms |
| Wi‑Fi directo del Mac, canal 36 | 99,9 | 20,1 / 24,3 ms | 5,6 / 10,7 ms |

![Barras horizontales de cuadros por segundo presentados en USB-C, Wi-Fi del router y Wi-Fi directo](docs/rendimiento/fps-por-conexion.png)

![Mediana y p95 de la latencia desde MediaCodec hasta SurfaceFlinger para las tres conexiones](docs/rendimiento/presentacion-por-conexion.png)

![Mediana y p95 del ping de la tablet al Mac por el router y por Wi-Fi directo](docs/rendimiento/latencia-red-wifi.png)

La latencia de presentación abarca el tramo de MediaCodec al compositor de Android. El ping mide el tiempo de ida y vuelta de la red. Los [datos por prueba](docs/rendimiento/v0.3.6.json) y los [benchmarks](LATENCY_BENCHMARKS.md) incluyen el procedimiento y las mediciones históricas por etapa de vídeo y controles.

## Entornos de prueba

### Android

Arranca un emulador de tablet con Android 15 y prueba el servidor con un cuadro H.264 generado por FFmpeg. Instala FFmpeg con el codificador libx264 antes de ejecutar la prueba. Ejecuta estos comandos en terminales separadas. Para crear el AVD, instala **Android SDK Command-line Tools (latest)** y acepta las licencias del SDK.

```bash
./scripts/android-emulator.sh
mkdir -p dist
(cd bridge && go build -o ../dist/display-bridge .)
(cd android && ./gradlew assembleDebug lintDebug)
python3 scripts/verify-android.py --serial emulator-5554 --bridge dist/display-bridge
```

La prueba automatizada borra los datos de la app únicamente en el emulador seleccionado, verifica que aparezca la imagen, inicia AudioTrack con PCM de prueba, envía un toque y una tecla, comprueba el túnel USB de adb y repite la conexión por IP. El túnel en el emulador valida el flujo de software. Para probar cable físico, permisos de la depuración USB, teclado Samsung y S Pen, repite la prueba en la tablet.

### macOS

`./mac/build.sh` compila la app arm64 y verifica su firma local con Xcode. `MAC_DEBUG=1 ./mac/build.sh` crea un paquete con símbolos de depuración para abrir el ejecutable en LLDB. La automatización de GitHub Actions usa un runner macOS 15 para compilar y un runner Linux para el APK y el análisis estático de Android.

Para verificar la sesión gráfica, ejecuta la app en una Mac o una VM macOS en hardware Apple. Completa estas comprobaciones con el visor:

1. Concede los dos permisos, inicia el servidor y conecta desde el visor. Comprueba que se ve el escritorio correcto y que el cursor coincide con los bordes.
2. Abre TextEdit. Verifica texto, selección con Mayúsculas y atajos con Cmd. Desconecta con una tecla pulsada y comprueba que el estado se libera.
3. Prueba toque, arrastre, desplazamiento de dos dedos y S Pen. Usa la tablet física para verificar hover y botón del lápiz.
4. Repite por Wi‑Fi, USB con Wi‑Fi desactivado y desde otra red por la VPN. Prueba Bluetooth únicamente si ambos sistemas ofrecen PAN.
5. Configura el inicio automático, deja conectado solo el adaptador HDMI y repite después de iniciar sesión. Comprueba que el código persiste.

Para verificar el protocolo sin plataforma gráfica, ejecuta `(cd bridge && go test -race ./...)`. Las pruebas cubren autenticación, sesión única, límites de fotograma, eventos, limpieza al desconectar y persistencia del código.
