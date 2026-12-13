import CoreMedia
import Foundation
import ScreenCaptureKit
import VideoToolbox

final class CaptureSink: NSObject, SCStreamOutput, SCStreamDelegate, @unchecked Sendable {
    private let queue: DispatchQueue
    private let pipe: FileHandle
    private let onFailure: (Error) -> Void
    private let encoder: VTCompressionSession
    private let audioSlots = DispatchSemaphore(value: 3)
    private var latestImage: CVPixelBuffer?
    private var active = false
    private var needsKeyframe = false
    private var inFlight = 0
    private var failed = false

    init(width: Int32, height: Int32, queue: DispatchQueue, pipe: FileHandle,
         onFailure: @escaping (Error) -> Void) throws {
        self.queue = queue
        self.pipe = pipe
        self.onFailure = onFailure
        var session: VTCompressionSession?
        let specification = [
            kVTVideoEncoderSpecification_EnableLowLatencyRateControl: true,
            kVTVideoEncoderSpecification_RequireHardwareAcceleratedVideoEncoder: true,
        ] as CFDictionary
        let status = VTCompressionSessionCreate(allocator: nil, width: width, height: height,
                                                codecType: kCMVideoCodecType_H264,
                                                encoderSpecification: specification,
                                                imageBufferAttributes: nil, compressedDataAllocator: nil,
                                                outputCallback: nil, refcon: nil,
                                                compressionSessionOut: &session)
        guard status == noErr, let session else { throw Self.codecError(status) }
        encoder = session
        super.init()
        // Keep text legible while staying far below the bandwidth of the JPEG stream.
        let bitrate = min(45_000_000, Int(width) * Int(height) * 16)
        let properties: [CFString: Any] = [
            kVTCompressionPropertyKey_RealTime: true,
            kVTCompressionPropertyKey_AllowFrameReordering: false,
            kVTCompressionPropertyKey_ExpectedFrameRate: 120,
            kVTCompressionPropertyKey_AverageBitRate: bitrate,
        ]
        for (key, value) in properties {
            let result = VTSessionSetProperty(encoder, key: key, value: value as CFTypeRef)
            guard result == noErr else { throw Self.codecError(result) }
        }
        let prepared = VTCompressionSessionPrepareToEncodeFrames(encoder)
        guard prepared == noErr else { throw Self.codecError(prepared) }
    }

    deinit {
        VTCompressionSessionInvalidate(encoder)
    }

    func requestKeyframe() {
        queue.async { [weak self] in
            guard let self else { return }
            self.active = true
            self.needsKeyframe = true
            self.encodeLatest()
        }
    }

    func idle() {
        queue.async { [weak self] in
            self?.active = false
            self?.needsKeyframe = false
        }
    }

    func sendAudio(_ packet: Data) {
        guard audioSlots.wait(timeout: .now()) == .success else { return }
        queue.async { [weak self] in
            guard let self else { return }
            defer { self.audioSlots.signal() }
            guard self.active, !self.failed else { return }
            do {
                try self.pipe.write(contentsOf: packet)
            } catch {
                self.fail(error)
            }
        }
    }

    func stream(_ stream: SCStream, didStopWithError error: Error) {
        onFailure(error)
    }

    func stream(_ stream: SCStream, didOutputSampleBuffer sample: CMSampleBuffer, of type: SCStreamOutputType) {
        guard !failed, type == .screen, sample.isValid,
              let attachments = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false)
                as? [[SCStreamFrameInfo: Any]],
              let rawStatus = attachments.first?[.status] as? Int,
              SCFrameStatus(rawValue: rawStatus) == .complete,
              let pixels = CMSampleBufferGetImageBuffer(sample) else { return }
        latestImage = pixels
        encodeLatest()
    }

    private func encodeLatest() {
        guard active, !failed, inFlight < 2, let latestImage else { return }
        let force = needsKeyframe
        needsKeyframe = false
        inFlight += 1
        let options = force ? [kVTEncodeFrameOptionKey_ForceKeyFrame: true] as CFDictionary : nil
        let timestamp = CMClockGetTime(CMClockGetHostTimeClock())
        let status = VTCompressionSessionEncodeFrame(
            encoder, imageBuffer: latestImage, presentationTimeStamp: timestamp, duration: .invalid,
            frameProperties: options, infoFlagsOut: nil
        ) { [weak self] status, flags, sample in
            guard let self else { return }
            self.queue.async { [weak self] in
                self?.encoded(status, flags: flags, sample: sample, forced: force)
            }
        }
        if status != noErr {
            inFlight -= 1
            fail(Self.codecError(status))
        }
    }

    private func encoded(_ status: OSStatus, flags: VTEncodeInfoFlags, sample: CMSampleBuffer?, forced: Bool) {
        inFlight -= 1
        guard active, !failed else { return }
        guard status == noErr else { fail(Self.codecError(status)); return }
        if flags.contains(.frameDropped) {
            needsKeyframe = needsKeyframe || forced
        } else if let sample, let packet = Self.makePacket(sample) {
            do {
                try pipe.write(contentsOf: packet)
            } catch {
                fail(error)
            }
        } else {
            fail(Self.codecError(-1))
        }
        if needsKeyframe { encodeLatest() }
    }

    private func fail(_ error: Error) {
        failed = true
        onFailure(error)
    }

    private static func codecError(_ status: OSStatus) -> NSError {
        NSError(domain: "MacTabletDisplay.H264", code: Int(status), userInfo: [
            NSLocalizedDescriptionKey: "Falló el codificador de vídeo H.264 (\(status))."
        ])
    }

    private static func makePacket(_ sample: CMSampleBuffer) -> Data? {
        guard let format = CMSampleBufferGetFormatDescription(sample),
              let block = CMSampleBufferGetDataBuffer(sample) else { return nil }
        let attachments = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false) as? [[String: Any]]
        let sync = attachments?.first?[kCMSampleAttachmentKey_NotSync as String] as? Bool != true
        var count = 0
        var headerLength: Int32 = 0
        guard CMVideoFormatDescriptionGetH264ParameterSetAtIndex(format, parameterSetIndex: 0,
                parameterSetPointerOut: nil, parameterSetSizeOut: nil,
                parameterSetCountOut: &count, nalUnitHeaderLengthOut: &headerLength) == noErr,
              (1...4).contains(headerLength) else { return nil }

        let length = CMBlockBufferGetDataLength(block)
        var frame = Data(count: length)
        let copied = frame.withUnsafeMutableBytes { bytes -> OSStatus in
            guard let start = bytes.baseAddress else { return -1 }
            return CMBlockBufferCopyDataBytes(block, atOffset: 0, dataLength: length, destination: start)
        }
        guard copied == noErr else { return nil }

        let startCode: [UInt8] = [0, 0, 0, 1]
        var packet = Data([0, 0, 0, 0, sync ? 1 : 0])
        packet.reserveCapacity(length + 256)
        if sync {
            for index in 0..<count {
                var parameter: UnsafePointer<UInt8>?
                var size = 0
                guard CMVideoFormatDescriptionGetH264ParameterSetAtIndex(format, parameterSetIndex: index,
                        parameterSetPointerOut: &parameter, parameterSetSizeOut: &size,
                        parameterSetCountOut: nil, nalUnitHeaderLengthOut: nil) == noErr,
                      let parameter else { return nil }
                packet.append(contentsOf: startCode)
                packet.append(parameter, count: size)
            }
        }
        let lengthBytes = Int(headerLength)
        var start = 0
        while start + lengthBytes <= frame.count {
            let size = frame[start..<(start + lengthBytes)].reduce(0) { $0 << 8 | Int($1) }
            start += lengthBytes
            guard size > 0, size <= frame.count - start else { return nil }
            packet.append(contentsOf: startCode)
            packet.append(contentsOf: frame[start..<(start + size)])
            start += size
        }
        guard start == frame.count, packet.count - 4 <= 8 * 1024 * 1024 else { return nil }
        var prefix = UInt32(packet.count - 4).bigEndian
        withUnsafeBytes(of: &prefix) { packet.replaceSubrange(0..<4, with: $0) }
        return packet
    }
}
