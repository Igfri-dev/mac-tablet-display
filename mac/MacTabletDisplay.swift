import AppKit
import ApplicationServices
import CoreMedia
import CoreVideo
import CryptoKit
import Darwin
import ScreenCaptureKit
import ServiceManagement

@main
@MainActor
final class MacTabletDisplay: NSObject, NSApplicationDelegate {
    private let input = RemoteInput()
    private let captureQueue = DispatchQueue(label: "com.mactablet.capture", qos: .userInitiated)
    private let status = NSTextField(wrappingLabelWithString: "")
    private let addresses = NSTextField(wrappingLabelWithString: "")
    private let pairing = NSTextField(labelWithString: "Disponible al iniciar.")
    private let indicator = NSProgressIndicator()
    private var window: NSWindow!
    private var startButton: NSButton!
    private var copyButton: NSButton!
    private var showButton: NSButton!
    private var loginButton: NSButton!
    private var usbButton: NSButton!
    private var virtualButton: NSButton!
    private var audioButton: NSButton!
    private let audio = TabletAudio()
    private let audioStatus = NSTextField(wrappingLabelWithString: "")
    private var audioSession = false
    private var audioGeneration = UUID()
    private var virtualDisplay: VirtualDisplay?
    private var usbTimer: Timer?
    private var usbProcess: Process?
    private var code: String?
    private var reveal = false
    private var generation = UUID()
    private var worker: Process?
    private var inbound: FileHandle?
    private var outbound: FileHandle?
    private var received = Data()
    private var stream: SCStream?
    private var sink: CaptureSink?
    private var awake: NSObjectProtocol?

    static func main() {
        signal(SIGPIPE, SIG_IGN)
        let app = NSApplication.shared
        let delegate = MacTabletDisplay()
        app.delegate = delegate
        app.setActivationPolicy(.regular)
        let menu = NSMenu()
        let application = NSMenuItem()
        let actions = NSMenu()
        actions.addItem(withTitle: "Salir de Mac Tablet Display",
                        action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        menu.addItem(application)
        menu.setSubmenu(actions, for: application)
        app.mainMenu = menu
        withExtendedLifetime(delegate) { app.run() }
    }

    func applicationDidFinishLaunching(_ notification: Notification) {
        buildWindow()
        updateAddresses()
        updateLoginButton()
        usbButton.state = UserDefaults.standard.bool(forKey: "automaticUSB") ? .on : .off
        virtualButton.state = UserDefaults.standard.bool(forKey: "useVirtualDisplay") ? .on : .off
        audioButton.state = UserDefaults.standard.object(forKey: "offerAudio") as? Bool == false ? .off : .on
        if CGPreflightScreenCaptureAccess() {
            start()
        } else {
            status.stringValue = "Concede el permiso de grabación de pantalla y luego inicia el servidor."
        }
        NSApp.activate(ignoringOtherApps: true)
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        window.makeKeyAndOrderFront(nil)
        return true
    }

    func applicationDidChangeScreenParameters(_ notification: Notification) {
        if stream != nil && virtualDisplay == nil && CGDisplayIsActive(input.display) == 0 {
            stop()
            start()
        }
    }

    func applicationWillTerminate(_ notification: Notification) {
        stop()
        audio.removeOutput()
    }

    private func buildWindow() {
        window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 592, height: 496),
                          styleMask: [.titled, .closable, .miniaturizable],
                          backing: .buffered, defer: false)
        window.title = "Mac Tablet Display Audio"
        window.isReleasedWhenClosed = false

        let content = NSStackView()
        content.orientation = .vertical
        content.alignment = .leading
        content.spacing = 13
        content.translatesAutoresizingMaskIntoConstraints = false
        window.contentView?.addSubview(content)
        if let root = window.contentView {
            NSLayoutConstraint.activate([
                content.leadingAnchor.constraint(equalTo: root.leadingAnchor, constant: 24),
                content.trailingAnchor.constraint(equalTo: root.trailingAnchor, constant: -24),
                content.topAnchor.constraint(equalTo: root.topAnchor, constant: 22)
            ])
        }

        let title = NSTextField(labelWithString: "Pantalla del Mac")
        title.font = .systemFont(ofSize: 26, weight: .semibold)
        content.addArrangedSubview(title)
        status.maximumNumberOfLines = 3
        content.addArrangedSubview(status)

        let permissions = NSStackView(views: [
            button("Permiso de pantalla", #selector(screenPermission)),
            button("Permiso de accesibilidad", #selector(accessibilityPermission))
        ])
        content.addArrangedSubview(permissions)

        addresses.maximumNumberOfLines = 4
        addresses.isSelectable = true
        content.addArrangedSubview(addresses)
        pairing.font = .monospacedSystemFont(ofSize: 13, weight: .regular)
        pairing.isSelectable = true
        content.addArrangedSubview(pairing)

        copyButton = button("Copiar código", #selector(copyCode))
        copyButton.isEnabled = false
        showButton = button("Mostrar código", #selector(toggleReveal))
        showButton.isEnabled = false
        content.addArrangedSubview(NSStackView(views: [
            showButton, copyButton, button("Actualizar direcciones", #selector(updateAddresses)),
            button("Huella SSH", #selector(copySSHFingerprint))
        ]))

        let usb = NSTextField(labelWithString: "USB: adb reverse tcp:47774 tcp:47774")
        usb.font = .monospacedSystemFont(ofSize: 12, weight: .regular)
        usb.isSelectable = true
        content.addArrangedSubview(usb)
        usbButton = NSButton(checkboxWithTitle: "Preparar USB automáticamente con adb",
                             target: self, action: #selector(toggleUSB))
        content.addArrangedSubview(usbButton)

        virtualButton = NSButton(checkboxWithTitle: "Usar pantalla virtual de hasta 120 Hz",
                                 target: self, action: #selector(toggleVirtualDisplay))
        content.addArrangedSubview(virtualButton)

        audioButton = NSButton(checkboxWithTitle: "Ofrecer salida de audio Galaxy Tab",
                               target: self, action: #selector(toggleAudio))
        content.addArrangedSubview(audioButton)
        audioStatus.maximumNumberOfLines = 2
        content.addArrangedSubview(audioStatus)

        startButton = button("Iniciar servidor", #selector(toggleServer))
        startButton.keyEquivalent = "\r"
        loginButton = button("Abrir al iniciar sesión", #selector(toggleLogin))
        indicator.style = .spinning
        indicator.controlSize = .small
        indicator.isDisplayedWhenStopped = false
        content.addArrangedSubview(NSStackView(views: [startButton, loginButton, indicator]))
        window.center()
        window.makeKeyAndOrderFront(nil)
    }

    private func button(_ title: String, _ action: Selector) -> NSButton {
        NSButton(title: title, target: self, action: action)
    }

    @objc private func screenPermission() {
        if CGRequestScreenCaptureAccess() {
            status.stringValue = "Permiso de pantalla concedido."
        } else {
            NSWorkspace.shared.open(URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_ScreenCapture")!)
            status.stringValue = "Activa el permiso de grabación de pantalla en Ajustes y vuelve a abrir la aplicación."
        }
    }

    @objc private func accessibilityPermission() {
        let options = [kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: true] as CFDictionary
        if AXIsProcessTrustedWithOptions(options) {
            status.stringValue = "Permiso de accesibilidad concedido."
        } else {
            NSWorkspace.shared.open(URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility")!)
            status.stringValue = "Activa Accesibilidad en Ajustes para usar teclado, tacto y S Pen."
        }
    }

    @objc private func toggleServer() {
        if worker != nil || !startButton.isEnabled {
            stop()
            status.stringValue = "Servidor detenido."
        } else {
            start()
        }
    }

    @objc private func updateAddresses() {
        var head: UnsafeMutablePointer<ifaddrs>?
        var ips = Set<String>()
        if getifaddrs(&head) == 0, let head {
            defer { freeifaddrs(head) }
            var next: UnsafeMutablePointer<ifaddrs>? = head
            while let entry = next?.pointee {
                next = entry.ifa_next
                guard let sockaddr = entry.ifa_addr, sockaddr.pointee.sa_family == UInt8(AF_INET),
                      entry.ifa_flags & UInt32(IFF_UP) != 0,
                      entry.ifa_flags & UInt32(IFF_LOOPBACK) == 0 else { continue }
                let capacity = Int(NI_MAXHOST)
                var host = [CChar](repeating: 0, count: capacity)
                if getnameinfo(sockaddr, socklen_t(sockaddr.pointee.sa_len), &host, socklen_t(capacity),
                               nil, 0, NI_NUMERICHOST) == 0 {
                    ips.insert(String(cString: host))
                }
            }
        }
        let available = ips.sorted().joined(separator: "  ·  ")
        addresses.stringValue = available.isEmpty
            ? "Puerto 47774  ·  Sin IP local disponible. USB usa 127.0.0.1."
            : "Puerto 47774  ·  IP: \(available)"
    }

    @objc private func toggleReveal() {
        reveal.toggle()
        updatePairing()
    }

    @objc private func copyCode() {
        guard let code else { return }
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(code, forType: .string)
    }

    @objc private func copySSHFingerprint() {
        let path = "/etc/ssh/ssh_host_ed25519_key.pub"
        guard let text = try? String(contentsOfFile: path, encoding: .utf8),
              let value = text.split(whereSeparator: \.isWhitespace).dropFirst().first,
              let publicKey = Data(base64Encoded: String(value)) else {
            status.stringValue = "No se encontró la clave pública SSH. Revisa Inicio de sesión remoto en Compartir."
            return
        }
        let hash = Data(SHA256.hash(data: publicKey)).base64EncodedString()
        let fingerprint = "SHA256:" + hash.replacingOccurrences(of: "=", with: "")
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(fingerprint, forType: .string)
        status.stringValue = "Huella SSH copiada. Úsala al configurar FileVault en la tablet."
    }

    private func updatePairing() {
        pairing.stringValue = code.map { reveal ? $0 : "Código de conexión oculto" } ?? "Disponible al iniciar."
        copyButton.isEnabled = code != nil
        showButton.isEnabled = code != nil
        showButton.title = reveal ? "Ocultar código" : "Mostrar código"
    }

    @objc private func toggleVirtualDisplay() {
        UserDefaults.standard.set(virtualButton.state == .on, forKey: "useVirtualDisplay")
        if worker != nil || !startButton.isEnabled {
            stop()
            start()
        }
    }

    @objc private func toggleAudio() {
        UserDefaults.standard.set(audioButton.state == .on, forKey: "offerAudio")
        updateAudio()
    }

    private func updateAudio() {
        let attempt = UUID()
        audioGeneration = attempt
        guard audioSession, audioButton.state == .on, let sink else {
            audio.stop()
            audioStatus.stringValue = ""
            return
        }
        audioStatus.stringValue = "Preparando la salida Galaxy Tab…"
        audio.start(send: { [weak sink] packet in
            sink?.sendAudio(packet)
        }) { [weak self] result in
            Task { @MainActor in
                guard let self, self.audioGeneration == attempt else { return }
                switch result {
                case .success:
                    self.audioStatus.stringValue = "En Sonido → Salida, selecciona Galaxy Tab (Mac Tablet Display)."
                case .failure(let error):
                    self.audioStatus.stringValue = error.localizedDescription
                }
            }
        }
    }

    @objc private func toggleUSB() {
        UserDefaults.standard.set(usbButton.state == .on, forKey: "automaticUSB")
        updateUSBTimer()
        if usbButton.state == .on && adbLocation() == nil {
            status.stringValue = "Instala Android Platform Tools para preparar USB automáticamente."
        }
    }

    private func adbLocation() -> String? {
        ["/opt/homebrew/bin/adb", "/usr/local/bin/adb",
         FileManager.default.homeDirectoryForCurrentUser
            .appendingPathComponent("Library/Android/sdk/platform-tools/adb").path]
            .first(where: { FileManager.default.isExecutableFile(atPath: $0) })
    }

    private func updateUSBTimer() {
        usbTimer?.invalidate()
        usbTimer = nil
        guard usbButton.state == .on, stream != nil else { return }
        prepareUSB()
        usbTimer = Timer.scheduledTimer(withTimeInterval: 5, repeats: true) { [weak self] _ in
            Task { @MainActor in self?.prepareUSB() }
        }
    }

    private func prepareUSB() {
        guard usbTimer != nil || (usbButton.state == .on && stream != nil),
              usbProcess?.isRunning != true, let adb = adbLocation() else { return }
        let process = Process()
        process.executableURL = URL(fileURLWithPath: adb)
        process.arguments = ["-d", "reverse", "--no-rebind", "tcp:47774", "tcp:47774"]
        process.standardOutput = FileHandle.nullDevice
        process.standardError = FileHandle.nullDevice
        do {
            try process.run()
            usbProcess = process
        } catch {
            status.stringValue = "No se pudo ejecutar adb: \(error.localizedDescription)"
        }
    }

    private func updateLoginButton() {
        loginButton.title = SMAppService.mainApp.status == .enabled
            ? "Quitar de inicio de sesión" : "Abrir al iniciar sesión"
    }

    @objc private func toggleLogin() {
        do {
            if SMAppService.mainApp.status == .enabled {
                try SMAppService.mainApp.unregister()
                status.stringValue = "La app se quitó de los ítems de inicio."
            } else {
                try SMAppService.mainApp.register()
                status.stringValue = "Revisa Ítems de inicio en Ajustes para confirmar que la app está habilitada."
            }
        } catch {
            status.stringValue = "No se pudo cambiar el inicio de sesión: \(error.localizedDescription)"
        }
        updateLoginButton()
    }

    private func start() {
        guard worker == nil else { return }
        guard CGPreflightScreenCaptureAccess() else {
            screenPermission()
            return
        }
        let batch = UUID()
        generation = batch
        status.stringValue = "Buscando una pantalla de macOS…"
        startButton.isEnabled = false
        indicator.startAnimation(nil)
        Task {
            do {
                let display = try await captureSource(batch: batch)
                guard generation == batch else { return }
                try await startCapture(display: display, batch: batch)
            } catch {
                if generation == batch {
                    fail(error)
                }
            }
        }
    }

    private func captureSource(batch: UUID) async throws -> SCDisplay {
        let main = CGMainDisplayID()
        // WindowServer may expose a default 60 Hz virtual display while headless.
        let hasMonitor = main != 0 && CGDisplayModelNumber(main) != 0x7669_7274
        if virtualButton.state == .off && hasMonitor {
            let content = try await SCShareableContent.excludingDesktopWindows(false, onScreenWindowsOnly: true)
            if let display = content.displays.first(where: { $0.displayID == main }) ?? content.displays.first {
                return display
            }
        }
        guard generation == batch else { throw CancellationError() }
        status.stringValue = "Creando pantalla virtual…"
        let display = try VirtualDisplay()
        virtualDisplay = display
        return try await display.captureSource()
    }

    private func startCapture(display: SCDisplay, batch: UUID) async throws {
        let frames = Pipe()
        let events = Pipe()
        let filter = SCContentFilter(display: display, excludingWindows: [])
        let nativeWidth = filter.contentRect.width * CGFloat(filter.pointPixelScale)
        let nativeHeight = filter.contentRect.height * CGFloat(filter.pointPixelScale)
        let landscape = nativeWidth >= nativeHeight
        let maxWidth: CGFloat = landscape ? 2960 : 1848
        let maxHeight: CGFloat = landscape ? 1848 : 2960
        let scale = min(1, maxWidth / nativeWidth, maxHeight / nativeHeight)
        let config = SCStreamConfiguration()
        config.width = max(2, Int(nativeWidth * scale) / 2 * 2)
        config.height = max(2, Int(nativeHeight * scale) / 2 * 2)
        config.minimumFrameInterval = CMTime(value: 1, timescale: 120)
        config.queueDepth = 4
        config.showsCursor = true
        config.pixelFormat = kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange
        let sink = try CaptureSink(width: Int32(config.width), height: Int32(config.height), queue: captureQueue,
                                   pipe: frames.fileHandleForWriting) { [weak self] error in
            DispatchQueue.main.async {
                guard let self, self.generation == batch else { return }
                if self.virtualDisplay == nil && CGDisplayIsActive(display.displayID) == 0 {
                    self.stop()
                    self.start()
                } else {
                    self.fail(error)
                }
            }
        }
        let stream = SCStream(filter: filter, configuration: config, delegate: sink)
        try stream.addStreamOutput(sink, type: .screen, sampleHandlerQueue: captureQueue)
        input.display = display.displayID
        self.sink = sink
        self.stream = stream
        try launchBridge(frames: frames, events: events, width: config.width, height: config.height, batch: batch)
        try await stream.startCapture()
        guard generation == batch else {
            try? await stream.stopCapture()
            return
        }
        awake = ProcessInfo.processInfo.beginActivity(options: [.idleDisplaySleepDisabled, .idleSystemSleepDisabled],
                                                       reason: "Servir la pantalla a la tablet")
        indicator.stopAnimation(nil)
        startButton.isEnabled = true
        startButton.title = "Detener servidor"
        updateUSBTimer()
        let source = virtualDisplay == nil ? "Pantalla principal" : "Pantalla virtual"
        status.stringValue = AXIsProcessTrusted() ? "\(source) disponible. La tablet ya puede conectarse."
            : "\(source) disponible. Concede Accesibilidad para controlar el Mac."
    }

    private func launchBridge(frames: Pipe, events: Pipe, width: Int, height: Int, batch: UUID) throws {
        let process = Process()
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        let identity = support.appendingPathComponent("MacTabletDisplay/identity.json")
        process.executableURL = Bundle.main.bundleURL.appendingPathComponent("Contents/MacOS/display-bridge")
        process.arguments = ["-bind", ":47774", "-identity", identity.path,
                             "-width", String(width), "-height", String(height)]
        process.standardInput = frames
        process.standardOutput = events
        inbound = events.fileHandleForReading
        outbound = frames.fileHandleForWriting
        worker = process
        process.terminationHandler = { [weak self] ending in
            let exitCode = ending.terminationStatus
            DispatchQueue.main.async {
                guard let self, self.generation == batch else { return }
                self.stop()
                self.status.stringValue = "El servidor terminó (\(exitCode)). Verifica que el puerto 47774 esté libre."
            }
        }
        try process.run()
        events.fileHandleForReading.readabilityHandler = { [weak self] handle in
            // A bounded FileHandle read can wait to fill its buffer or reach EOF.
            let data = handle.availableData
            guard !data.isEmpty else {
                handle.readabilityHandler = nil
                return
            }
            DispatchQueue.main.async {
                guard let self, self.generation == batch else { return }
                self.receive(data)
            }
        }
    }

    private func receive(_ data: Data) {
        received.append(data)
        while let newline = received.firstIndex(of: 10) {
            let line = Data(received[..<newline])
            received.removeSubrange(...newline)
            guard let message = (try? JSONSerialization.jsonObject(with: line)) as? [String: Any] else { continue }
            if message["type"] as? String == "ready" {
                code = message["code"] as? String
                updatePairing()
            } else if message["type"] as? String == "keyframe" {
                sink?.requestKeyframe()
            } else if message["type"] as? String == "video_idle" {
                sink?.idle()
            } else if let type = message["type"] as? String, type == "audio_start" || type == "audio_stop" {
                audioSession = type == "audio_start"
                updateAudio()
            } else {
                input.receive(message)
            }
        }
    }

    private func fail(_ error: Error) {
        stop()
        status.stringValue = "No se pudo continuar: \(error.localizedDescription)"
    }

    private func stop() {
        generation = UUID()
        audioSession = false
        updateAudio()
        usbTimer?.invalidate()
        usbTimer = nil
        if let usbProcess, usbProcess.isRunning { usbProcess.terminate() }
        usbProcess = nil
        input.reset()
        let previousStream = stream
        stream = nil
        sink = nil
        if let previousStream {
            Task { try? await previousStream.stopCapture() }
        }
        virtualDisplay?.stop()
        virtualDisplay = nil
        if let awake { ProcessInfo.processInfo.endActivity(awake) }
        awake = nil
        inbound?.readabilityHandler = nil
        inbound = nil
        if let worker, worker.isRunning { worker.terminate() }
        worker = nil
        // Keep the writing handle alive until any in-flight capture callback returns.
        // The child's exit closes the read end and unblocks a pending write.
        outbound = nil
        received.removeAll()
        code = nil
        reveal = false
        updatePairing()
        indicator.stopAnimation(nil)
        startButton.isEnabled = true
        startButton.title = "Iniciar servidor"
    }
}
