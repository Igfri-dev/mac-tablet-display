import AppKit
import QuartzCore

final class VideoPattern: NSView {
    var fullScreen = false
    private var offset: CGFloat = 0
    private var frames = 0
    private let started = ProcessInfo.processInfo.systemUptime
    private lazy var texture: NSImage = {
        let width = 1920
        let height = 1200
        var seed: UInt64 = 17
        var pixels = Data(count: width * height * 4)
        pixels.withUnsafeMutableBytes { (bytes: UnsafeMutableRawBufferPointer) in
            let rgba = bytes.bindMemory(to: UInt8.self)
            for y in 0..<height {
                for x in 0..<width {
                    let index = (y * width + x) * 4
                    let tile = ((x / 12) * 739 + (y / 12) * 2897) % 256
                    seed = 2862933555777941757 &* seed &+ 3037000493
                    rgba[index] = UInt8((Int(seed >> 60) + tile) % 256)
                    rgba[index + 1] = UInt8((tile * 3) % 256)
                    rgba[index + 2] = UInt8((tile * 5) % 256)
                    rgba[index + 3] = 255
                }
            }
        }
        let image = CGImage(width: width, height: height, bitsPerComponent: 8, bitsPerPixel: 32,
            bytesPerRow: width * 4, space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.noneSkipLast.rawValue),
            provider: CGDataProvider(data: pixels as CFData)!, decode: nil,
            shouldInterpolate: false, intent: .defaultIntent)!
        return NSImage(cgImage: image, size: NSSize(width: width, height: height))
    }()

    @objc func advance(_ link: CADisplayLink) {
        let period = fullScreen ? bounds.width : bounds.width - 16
        offset = (offset + 11).truncatingRemainder(dividingBy: period)
        frames += 1
        display()
    }

    override func draw(_ dirtyRect: NSRect) {
        if fullScreen {
            texture.draw(in: bounds.offsetBy(dx: offset, dy: 0))
            texture.draw(in: bounds.offsetBy(dx: offset - bounds.width, dy: 0))
            return
        }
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

guard (3...4).contains(CommandLine.arguments.count),
      let duration = Double(CommandLine.arguments[2]), duration > 0,
      let screen = NSScreen.screens.first(where: { $0.localizedName == CommandLine.arguments[1] }) else {
    fputs("Uso: video-pattern NOMBRE_PANTALLA SEGUNDOS [light|full-screen]\n", stderr)
    exit(2)
}
let app = NSApplication.shared
app.setActivationPolicy(.prohibited)
let fullScreen = CommandLine.arguments.last == "full-screen"
let size = fullScreen ? screen.frame.size : NSSize(width: 800, height: 450)
let window = NSWindow(contentRect: NSRect(x: screen.frame.midX - size.width / 2,
                                          y: screen.frame.midY - size.height / 2,
                                          width: size.width, height: size.height),
                      styleMask: .borderless, backing: .buffered, defer: false)
window.level = .floating
let view = VideoPattern(frame: NSRect(origin: .zero, size: size))
view.fullScreen = fullScreen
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
