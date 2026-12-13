import AppKit
import ApplicationServices
import CoreGraphics

@MainActor
final class RemoteInput {
    private let source = CGEventSource(stateID: .hidSystemState)
    private var pressed = Set<CGKeyCode>()
    private var button: Int?
    private var point = CGPoint.zero
    private var lastClick = Date.distantPast
    private var lastClickPoint = CGPoint.zero
    private var lastButton = 0
    private var clickCount: Int64 = 0
    private var scrollRemainder = CGPoint.zero

    var display = CGMainDisplayID()

    func receive(_ message: [String: Any]) {
        guard let type = message["type"] as? String else { return }
        if type == "reset" {
            reset()
            return
        }
        guard AXIsProcessTrusted() else { return }
        switch type {
        case "pointer":
            guard let action = message["action"] as? String,
                  let x = message["x"] as? Double, let y = message["y"] as? Double else { return }
            let bounds = CGDisplayBounds(display)
            guard !bounds.isEmpty, !bounds.isNull else { return }
            point = CGPoint(x: bounds.minX + x * max(0, bounds.width - 1),
                            y: bounds.minY + y * max(0, bounds.height - 1))
            pointer(action, button: message["button"] as? Int ?? 0, pressure: message["pressure"] as? Double ?? 0)
        case "scroll":
            let x = (message["dx"] as? Double ?? 0) + scrollRemainder.x
            let y = (message["dy"] as? Double ?? 0) + scrollRemainder.y
            let dx = Int32(x)
            let dy = Int32(y)
            scrollRemainder = CGPoint(x: x - Double(dx), y: y - Double(dy))
            if dx != 0 || dy != 0 {
                let event = CGEvent(scrollWheelEvent2Source: source, units: .pixel,
                                    wheelCount: 2, wheel1: dy, wheel2: dx, wheel3: 0)
                event?.post(tap: .cghidEventTap)
            }
        case "key":
            guard let code = message["key"] as? Int, (0...127).contains(code),
                  let action = message["action"] as? String else { return }
            key(CGKeyCode(code), down: action == "down", mods: message["mods"] as? Int ?? 0)
        default:
            break
        }
    }

    func reset() {
        if let button {
            pointer("up", button: button, pressure: 0)
        }
        for code in Array(pressed) {
            key(code, down: false, mods: 0)
        }
        lastClick = .distantPast
        clickCount = 0
        scrollRemainder = .zero
    }

    private func key(_ code: CGKeyCode, down: Bool, mods: Int) {
        let held = pressed.contains(code)
        let event = CGEvent(keyboardEventSource: source, virtualKey: code, keyDown: down)
        var flags = CGEventFlags()
        if mods & 1 != 0 { flags.insert(.maskShift) }
        if mods & 2 != 0 { flags.insert(.maskAlternate) }
        if mods & 4 != 0 { flags.insert(.maskControl) }
        if mods & 8 != 0 { flags.insert(.maskCommand) }
        let modifier: CGEventFlags?
        switch code {
        case 56, 60: modifier = .maskShift
        case 58, 61: modifier = .maskAlternate
        case 59, 62: modifier = .maskControl
        case 54, 55: modifier = .maskCommand
        default: modifier = nil
        }
        if let modifier {
            event?.type = .flagsChanged
            if down {
                flags.insert(modifier)
            } else {
                flags.remove(modifier)
            }
        }
        event?.flags = flags
        if down {
            pressed.insert(code)
            event?.setIntegerValueField(.keyboardEventAutorepeat, value: held ? 1 : 0)
        } else {
            pressed.remove(code)
        }
        event?.post(tap: .cghidEventTap)
    }

    private func pointer(_ action: String, button newButton: Int, pressure: Double) {
        let activeButton = button ?? newButton
        let right = activeButton == 1
        let type: CGEventType
        switch action {
        case "down":
            guard button == nil else { return }
            button = newButton
            let now = Date()
            let near = hypot(point.x - lastClickPoint.x, point.y - lastClickPoint.y) <= 5
            if near && newButton == lastButton && now.timeIntervalSince(lastClick) <= NSEvent.doubleClickInterval {
                clickCount += 1
            } else {
                clickCount = 1
            }
            lastClick = now
            lastClickPoint = point
            lastButton = newButton
            type = right ? .rightMouseDown : .leftMouseDown
        case "up":
            guard button != nil else { return }
            button = nil
            type = right ? .rightMouseUp : .leftMouseUp
        default:
            type = button == nil ? .mouseMoved : (right ? .rightMouseDragged : .leftMouseDragged)
        }
        let event = CGEvent(mouseEventSource: source, mouseType: type, mouseCursorPosition: point,
                            mouseButton: right ? .right : .left)
        event?.setDoubleValueField(.mouseEventPressure, value: pressure)
        if type != .mouseMoved {
            event?.setIntegerValueField(.mouseEventClickState, value: clickCount)
        }
        event?.post(tap: .cghidEventTap)
    }
}
