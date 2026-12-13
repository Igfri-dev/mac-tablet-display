import CoreAudio
import Foundation
import os

@available(macOS 14.2, *)
final class TabletAudio: @unchecked Sendable {
    static let outputName = "Galaxy Tab (Mac Tablet Display)"
    private static let outputUID = "com.mactablet.display.tablet-audio"
    private static let system = AudioObjectID(kAudioObjectSystemObject)

    private struct AudioError: LocalizedError {
        let operation: String
        let status: OSStatus

        var errorDescription: String? { "\(operation) (\(status))." }
    }

    private struct PublishedOutput: Sendable {
        let id: AudioDeviceID
        let previous: AudioDeviceID
        let previousSystem: AudioDeviceID
    }

    private let control = DispatchQueue(label: "com.mactablet.audio-control")
    private let published = OSAllocatedUnfairLock<PublishedOutput?>(initialState: nil)
    private var monitor: AudioDeviceID = 0
    private var tap: AudioObjectID = 0
    private var reader: AudioDeviceIOProcID?

    func start(send: @escaping @Sendable (Data) -> Void,
               report: @escaping @Sendable (Result<Void, Error>) -> Void) {
        control.async {
            self.close()
            do {
                try self.open(send: send)
                report(.success(()))
            } catch {
                self.close()
                report(.failure(error))
            }
        }
    }

    func stop() {
        control.async { self.close() }
    }

    // The public device belongs to the user session. Remove it even when quitting.
    func removeOutput() {
        guard let output = published.withLock({ state in
            let old = state
            state = nil
            return old
        }) else { return }
        Self.restoreDefault(kAudioHardwarePropertyDefaultOutputDevice, from: output.id, to: output.previous)
        Self.restoreDefault(kAudioHardwarePropertyDefaultSystemOutputDevice, from: output.id, to: output.previousSystem)
        AudioHardwareDestroyAggregateDevice(output.id)
    }

    private func open(send: @escaping @Sendable (Data) -> Void) throws {
        if let stale = Self.devices().first(where: { Self.uid(of: $0) == Self.outputUID }) {
            try Self.check(AudioHardwareDestroyAggregateDevice(stale), "No se pudo retirar una salida Galaxy Tab anterior")
        }
        let previous = Self.defaultDevice(kAudioHardwarePropertyDefaultOutputDevice)
        let previousSystem = Self.defaultDevice(kAudioHardwarePropertyDefaultSystemOutputDevice)
        guard let backend = Self.uid(of: previous) else {
            throw AudioError(operation: "Core Audio no tiene una salida disponible", status: -1)
        }
        let output = try Self.aggregate([
            kAudioAggregateDeviceNameKey: Self.outputName,
            kAudioAggregateDeviceUIDKey: Self.outputUID,
            kAudioAggregateDeviceSubDeviceListKey: [[kAudioSubDeviceUIDKey: backend]],
            kAudioAggregateDeviceMainSubDeviceKey: backend,
            kAudioAggregateDeviceIsPrivateKey: false,
        ])
        published.withLock { $0 = PublishedOutput(id: output, previous: previous, previousSystem: previousSystem) }

        // Tap only the new device. The selected physical output remains untouched.
        let spec = CATapDescription(excludingProcesses: [], deviceUID: Self.outputUID, stream: 0)
        spec.isPrivate = true
        spec.isMixdown = true
        spec.isMono = false
        spec.muteBehavior = .mutedWhenTapped
        try Self.check(AudioHardwareCreateProcessTap(spec, &tap), "No se pudo capturar el audio de Galaxy Tab")
        var format = AudioStreamBasicDescription()
        var property = Self.address(kAudioTapPropertyFormat)
        var size = UInt32(MemoryLayout.size(ofValue: format))
        try Self.check(AudioObjectGetPropertyData(tap, &property, 0, nil, &size, &format), "No se pudo leer el formato del audio")
        guard format.mFormatID == kAudioFormatLinearPCM, format.mFormatFlags & kAudioFormatFlagIsFloat != 0,
              format.mBitsPerChannel == 32, (8000...192_000).contains(format.mSampleRate) else {
            throw AudioError(operation: "El formato de audio de Galaxy Tab no es compatible", status: -1)
        }
        let rate = UInt32(format.mSampleRate.rounded())
        monitor = try Self.aggregate([
            kAudioAggregateDeviceNameKey: "Mac Tablet Display Audio Monitor",
            kAudioAggregateDeviceUIDKey: Self.outputUID + ".monitor." + spec.uuid.uuidString,
            kAudioAggregateDeviceIsPrivateKey: true,
            kAudioAggregateDeviceTapListKey: [[kAudioSubTapUIDKey: spec.uuid.uuidString,
                                             kAudioSubTapDriftCompensationKey: true]],
        ])
        try Self.check(AudioDeviceCreateIOProcIDWithBlock(&reader, monitor, nil) { _, buffers, _, _, _ in
            Self.capture(buffers, rate: rate, send: send)
        }, "No se pudo iniciar la lectura de audio")
        try Self.check(AudioDeviceStart(monitor, reader), "No se pudo leer la salida Galaxy Tab")
    }

    private static func capture(_ buffers: UnsafePointer<AudioBufferList>, rate: UInt32,
                                send: (Data) -> Void) {
        let list = UnsafeMutableAudioBufferListPointer(UnsafeMutablePointer(mutating: buffers))
        guard let left = list.first, left.mNumberChannels > 0,
              let leftSamples = left.mData?.assumingMemoryBound(to: Float.self) else { return }
        let interleaved = left.mNumberChannels > 1
        let right = !interleaved && list.count > 1 && list[1].mNumberChannels > 0 ? list[1] : left
        guard let rightSamples = right.mData?.assumingMemoryBound(to: Float.self) else { return }
        let leftStride = Int(left.mNumberChannels)
        let rightStride = Int(right.mNumberChannels)
        let total = min(Int(left.mDataByteSize) / (4 * leftStride), Int(right.mDataByteSize) / (4 * rightStride))
        for offset in stride(from: 0, to: total, by: 512) {
            let frames = min(512, total - offset)
            var packet = Data(count: 9 + frames * 4)
            packet.withUnsafeMutableBytes { (bytes: UnsafeMutableRawBufferPointer) in
                var length = UInt32(5 + frames * 4).bigEndian
                withUnsafeBytes(of: &length) { bytes[0..<4].copyBytes(from: $0) }
                bytes[4] = 2
                var encodedRate = rate.bigEndian
                withUnsafeBytes(of: &encodedRate) { bytes[5..<9].copyBytes(from: $0) }
                for frame in 0..<frames {
                    let l = Self.pcm(leftSamples[(frame + offset) * leftStride])
                    let r = Self.pcm(rightSamples[(frame + offset) * rightStride + (interleaved ? 1 : 0)])
                    let index = 9 + 4 * frame
                    bytes[index] = UInt8(truncatingIfNeeded: l)
                    bytes[index + 1] = UInt8(truncatingIfNeeded: l >> 8)
                    bytes[index + 2] = UInt8(truncatingIfNeeded: r)
                    bytes[index + 3] = UInt8(truncatingIfNeeded: r >> 8)
                }
            }
            send(packet)
        }
    }

    private static func pcm(_ sample: Float) -> Int16 {
        guard sample.isFinite else { return 0 }
        return Int16(max(-32768, min(32767, sample * 32768)))
    }

    private func close() {
        if let reader {
            AudioDeviceStop(monitor, reader)
            AudioDeviceDestroyIOProcID(monitor, reader)
            self.reader = nil
        }
        if monitor != 0 {
            AudioHardwareDestroyAggregateDevice(monitor)
            monitor = 0
        }
        if tap != 0 {
            AudioHardwareDestroyProcessTap(tap)
            tap = 0
        }
        removeOutput()
    }

    private static func aggregate(_ description: [String: Any]) throws -> AudioDeviceID {
        var device: AudioDeviceID = 0
        try check(AudioHardwareCreateAggregateDevice(description as CFDictionary, &device),
                  "No se pudo crear la salida de audio")
        return device
    }

    private static func check(_ status: OSStatus, _ operation: String) throws {
        if status != noErr { throw AudioError(operation: operation, status: status) }
    }

    private static func address(_ selector: AudioObjectPropertySelector) -> AudioObjectPropertyAddress {
        .init(mSelector: selector, mScope: kAudioObjectPropertyScopeGlobal, mElement: kAudioObjectPropertyElementMain)
    }

    private static func devices() -> [AudioDeviceID] {
        var query = address(kAudioHardwarePropertyDevices)
        var size: UInt32 = 0
        guard AudioObjectGetPropertyDataSize(system, &query, 0, nil, &size) == noErr else { return [] }
        var ids = [AudioDeviceID](repeating: 0, count: Int(size) / MemoryLayout<AudioDeviceID>.size)
        guard AudioObjectGetPropertyData(system, &query, 0, nil, &size, &ids) == noErr else { return [] }
        return ids
    }

    private static func defaultDevice(_ selector: AudioObjectPropertySelector) -> AudioDeviceID {
        var query = address(selector)
        var id: AudioDeviceID = 0
        var size = UInt32(MemoryLayout.size(ofValue: id))
        AudioObjectGetPropertyData(system, &query, 0, nil, &size, &id)
        return id
    }

    private static func restoreDefault(_ selector: AudioObjectPropertySelector, from: AudioDeviceID, to: AudioDeviceID) {
        guard defaultDevice(selector) == from, devices().contains(to) else { return }
        var query = address(selector)
        var device = to
        AudioObjectSetPropertyData(system, &query, 0, nil, UInt32(MemoryLayout.size(ofValue: device)), &device)
    }

    private static func uid(of device: AudioDeviceID) -> String? {
        var query = address(kAudioDevicePropertyDeviceUID)
        var value: Unmanaged<CFString>?
        var size = UInt32(MemoryLayout.size(ofValue: value))
        guard AudioObjectGetPropertyData(device, &query, 0, nil, &size, &value) == noErr else { return nil }
        return value?.takeRetainedValue() as String?
    }
}
