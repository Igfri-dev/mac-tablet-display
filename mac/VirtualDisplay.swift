import AppKit
import ScreenCaptureKit

@MainActor
final class VirtualDisplay {
    private let worker = Process()
    private let input = Pipe()
    private let output = Pipe()
    private var id: CGDirectDisplayID?

    init() throws {
        worker.executableURL = Bundle.main.bundleURL.appendingPathComponent("Contents/MacOS/virtual-display")
        worker.standardInput = input
        worker.standardOutput = output
        try worker.run()
        output.fileHandleForReading.readabilityHandler = { [weak self] handle in
            let data = handle.availableData
            handle.readabilityHandler = nil
            let identifier = CGDirectDisplayID(String(decoding: data, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines))
            Task { @MainActor in self?.id = identifier }
        }
    }

    func captureSource() async throws -> SCDisplay {
        // WindowServer can list the display before ScreenCaptureKit can capture it.
        let clock = ContinuousClock()
        let deadline = clock.now.advanced(by: .seconds(5))
        while worker.isRunning && clock.now < deadline {
            if let id, CGDisplayIsActive(id) != 0, configureMode(id),
               let content = try? await SCShareableContent.excludingDesktopWindows(false, onScreenWindowsOnly: true),
               let display = content.displays.first(where: { $0.displayID == id && $0.width == 1920 && $0.height == 1200 }) {
                return display
            }
            try await Task.sleep(for: .milliseconds(150))
        }
        throw NSError(domain: "MacTabletDisplay.VirtualDisplay", code: 1, userInfo: [
            NSLocalizedDescriptionKey: "macOS no pudo activar la pantalla virtual."
        ])
    }

    private func configureMode(_ id: CGDirectDisplayID) -> Bool {
        if let current = CGDisplayCopyDisplayMode(id), isCaptureMode(current) {
            return true
        }
        let modes = CGDisplayCopyAllDisplayModes(id, nil) as? [CGDisplayMode]
        guard let target = modes?.first(where: isCaptureMode) else { return false }
        return CGDisplaySetDisplayMode(id, target, nil) == .success
    }

    private func isCaptureMode(_ mode: CGDisplayMode) -> Bool {
        mode.width == 1920 && mode.height == 1200 && abs(mode.refreshRate - 120) < 0.5
    }

    func stop() {
        output.fileHandleForReading.readabilityHandler = nil
        if worker.isRunning { worker.terminate() }
    }
}
