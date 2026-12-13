import AppKit
import QuartzCore

final class VideoPattern: NSView {
    private var offset: CGFloat = 0
    private var frames = 0
    private let started = ProcessInfo.processInfo.systemUptime

    @objc func advance(_ link: CADisplayLink) {
        offset = (offset + 11).truncatingRemainder(dividingBy: bounds.width - 16)
        frames += 1
        display()
    }

    override func draw(_ dirtyRect: NSRect) {
        NSColor.black.setFill()
        bounds.fill()
        NSColor.white.setFill()
        NSRect(x: offset, y: 20, width: 16, height: bounds.height - 40).fill()
    }

    func summarize() {
        let seconds = ProcessInfo.processInfo.systemUptime - started
        print(String(format: "Patrón Mac: %d actualizaciones en %.2f s (%.1f Hz).", frames, seconds, Double(frames) / seconds))
    }
}

guard CommandLine.arguments.count == 3,
      let duration = Double(CommandLine.arguments[2]), duration > 0,
      let screen = NSScreen.screens.first(where: { $0.localizedName == CommandLine.arguments[1] }) else {
    fputs("Uso: video-pattern NOMBRE_PANTALLA SEGUNDOS\n", stderr)
    exit(2)
}
let app = NSApplication.shared
app.setActivationPolicy(.prohibited)
let size = NSSize(width: 800, height: 450)
let window = NSWindow(contentRect: NSRect(x: screen.frame.midX - size.width / 2,
                                          y: screen.frame.midY - size.height / 2,
                                          width: size.width, height: size.height),
                      styleMask: .borderless, backing: .buffered, defer: false)
window.level = .floating
let view = VideoPattern(frame: NSRect(origin: .zero, size: size))
window.contentView = view
window.orderFrontRegardless()
let link = screen.displayLink(target: view, selector: #selector(VideoPattern.advance(_:)))
let maxRate = Float(screen.maximumFramesPerSecond)
link.preferredFrameRateRange = CAFrameRateRange(minimum: maxRate, maximum: maxRate, preferred: maxRate)
link.add(to: .main, forMode: .common)
Timer.scheduledTimer(withTimeInterval: duration, repeats: false) { _ in
    view.summarize()
    exit(0)
}
app.run()
