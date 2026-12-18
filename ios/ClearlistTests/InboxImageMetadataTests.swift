//
//  InboxImageMetadataTests.swift
//  ClearlistTests
//
//  DEV-03: an image comes out of the Smart Inbox outbox without its location, device and time, with the
//  same pixel size, and with the size and SHA-256 of the file that is actually stored.
//

import CryptoKit
import CoreGraphics
import Foundation
import ImageIO
import Testing
@testable import Clearlist

struct InboxImageMetadataTests {
    private func outbox() -> InboxOutbox {
        InboxOutbox(directory: FileManager.default.temporaryDirectory.appendingPathComponent("outbox-\(UUID().uuidString)"))
    }

    /// A picture with GPS, a make, a lens, a time and an IPTC caption. Nil when this device can't write the type.
    private func photo(type: String, ext: String, orientation: Int = 1) -> URL? {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("photo-\(UUID().uuidString).\(ext)")
        guard let context = CGContext(data: nil, width: 60, height: 40, bitsPerComponent: 8, bytesPerRow: 0,
                                      space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue),
              let destination = CGImageDestinationCreateWithURL(url as CFURL, type as CFString, 1, nil) else { return nil }
        for x in stride(from: 0, to: 60, by: 4) {
            context.setFillColor(red: CGFloat(x) / 60, green: 0.4, blue: 0.7, alpha: 1)
            context.fill(CGRect(x: x, y: 0, width: 4, height: 40))
        }
        guard let image = context.makeImage() else { return nil }
        let properties: [CFString: Any] = [
            kCGImagePropertyOrientation: orientation,
            kCGImagePropertyGPSDictionary: [kCGImagePropertyGPSLatitude: 51.5, kCGImagePropertyGPSLatitudeRef: "N",
                                            kCGImagePropertyGPSLongitude: 0.12, kCGImagePropertyGPSLongitudeRef: "W"],
            kCGImagePropertyTIFFDictionary: [kCGImagePropertyTIFFMake: "CanaryPhone", kCGImagePropertyTIFFModel: "X1"],
            kCGImagePropertyExifDictionary: [kCGImagePropertyExifDateTimeOriginal: "2026:12:18 10:00:00",
                                             kCGImagePropertyExifLensModel: "CanaryLens"],
            kCGImagePropertyIPTCDictionary: [kCGImagePropertyIPTCCaptionAbstract: "CanaryCaption"],
        ]
        CGImageDestinationAddImage(destination, image, properties as CFDictionary)
        return CGImageDestinationFinalize(destination) ? url : nil
    }

    private func properties(_ url: URL) throws -> [String: Any] {
        let source = try #require(CGImageSourceCreateWithURL(url as CFURL, nil))
        return try #require(CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [String: Any])
    }

    private func sha256(_ data: Data) -> String { SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined() }

    private func check(type: String, ext: String, mime: String, orientation: Int = 1) throws {
        guard let source = photo(type: type, ext: ext, orientation: orientation) else { return }
        let box = outbox()
        defer { try? FileManager.default.removeItem(at: box.directory); try? FileManager.default.removeItem(at: source) }
        let before = try properties(source)
        #expect(before["{GPS}"] != nil)
        let item = try box.enqueueFile(copying: source, name: "photo.\(ext)", mimeType: mime, scope: "alice", captureID: UUID())
        let stored = try #require(box.payloadURL(for: item))
        let bytes = try Data(contentsOf: stored)
        // No location, device, time or caption, in the metadata or anywhere in the bytes.
        let after = try properties(stored)
        for key in ["{GPS}", "{IPTC}"] { #expect(after[key] == nil, "\(key)") }
        #expect((after["{TIFF}"] as? [String: Any])?["Make"] == nil)
        #expect((after["{Exif}"] as? [String: Any])?["DateTimeOriginal"] == nil)
        #expect((after["{Exif}"] as? [String: Any])?["LensModel"] == nil)
        let text = String(decoding: bytes.map { $0 < 32 || $0 > 126 ? 46 : $0 }, as: UTF8.self)
        for canary in ["CanaryPhone", "CanaryLens", "CanaryCaption", "2026:12:18"] { #expect(!text.contains(canary), "\(canary)") }
        // The same picture size, upright (a lossless copy keeps the orientation flag, a redraw bakes it in).
        let swaps = (after["Orientation"] as? Int ?? 1) == 1 && orientation >= 5
        #expect(after["PixelWidth"] as? Int == (swaps ? 40 : 60))
        #expect(after["PixelHeight"] as? Int == (swaps ? 60 : 40))
        // The envelope's size and hash are those of the stripped file.
        #expect(item.byteCount == Int64(bytes.count))
        #expect(item.sha256 == sha256(bytes))
        #expect(bytes.count <= InboxOutbox.maxFileBytes)
    }

    @Test func aJPEGWithGPSComesOutWithoutIt() throws { try check(type: "public.jpeg", ext: "jpg", mime: "image/jpeg") }
    @Test func aRotatedJPEGKeepsItsPixelsAndOrientation() throws {
        try check(type: "public.jpeg", ext: "jpg", mime: "image/jpeg", orientation: 6)
    }
    @Test func aPNGWithMetadataComesOutWithoutIt() throws { try check(type: "public.png", ext: "png", mime: "image/png") }
    @Test func aHEICWithGPSComesOutWithoutIt() throws { try check(type: "public.heic", ext: "heic", mime: "image/heic") }

    @Test func aPDFAndTextAreStoredByteForByte() throws {
        let box = outbox()
        let source = FileManager.default.temporaryDirectory.appendingPathComponent("doc-\(UUID().uuidString).pdf")
        defer { try? FileManager.default.removeItem(at: box.directory); try? FileManager.default.removeItem(at: source) }
        let bytes = Data("%PDF-1.7 Exif GPS CanaryPhone".utf8)
        try bytes.write(to: source)
        let item = try box.enqueueFile(copying: source, name: "a.pdf", mimeType: "application/pdf", scope: "alice", captureID: UUID())
        #expect(try Data(contentsOf: #require(box.payloadURL(for: item))) == bytes)
        #expect(item.sha256 == sha256(bytes))
    }

    @Test func bytesThatAreNotAReadableImageAreStoredAsTheyCame() throws {
        let box = outbox()
        let source = FileManager.default.temporaryDirectory.appendingPathComponent("fake-\(UUID().uuidString).png")
        defer { try? FileManager.default.removeItem(at: box.directory); try? FileManager.default.removeItem(at: source) }
        let bytes = Data([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4])
        try bytes.write(to: source)
        let item = try box.enqueueFile(copying: source, name: "a.png", mimeType: "image/png", scope: "alice", captureID: UUID())
        #expect(try Data(contentsOf: #require(box.payloadURL(for: item))) == bytes)
    }
}
