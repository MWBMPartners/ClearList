//
//  ServicesInboxImageMetadata.swift
//  Clearlist
//
//  Removes the hidden data from an image before it is queued for the Smart Inbox (GDPR sweep DEV-03).
//  A photo carries EXIF (where and when it was taken, the phone's make and model, a serial number), GPS,
//  XMP, IPTC and maker notes. No inbox feature reads any of it (dates come from what is printed in the
//  image), so it never leaves the device. Shared with the share extension, so Foundation and ImageIO only.
//
//  Lossless first: `CGImageDestinationCopyImageSource` copies the compressed picture as it is, leaving out
//  GPS, EXIF, XMP, IPTC and maker notes, and the orientation flag (the one number a viewer needs to show the
//  picture the right way up) is put back on the clean copy. The result is read back and checked. Only when
//  the copy can't be made or isn't clean (HEIC and PNG, which ImageIO copies with their metadata) is the
//  picture redrawn upright, with the orientation baked in, and compressed again with no metadata at all.
//  The Android twin is `InboxImageMetadata`.
//

import Foundation
import ImageIO

nonisolated enum InboxImageMetadata {
    /// The types the inbox takes as pictures (CONTRACT section 6). A PDF or text file is never touched.
    static func isImage(mimeType: String?) -> Bool {
        guard let mime = mimeType?.lowercased() else { return false }
        return ["image/jpeg", "image/png", "image/heic", "image/heif"].contains(mime)
    }

    enum Outcome: Equatable, Sendable {
        /// Not an image ImageIO can read: left as it was (nothing a reader could use in it).
        case unreadable
        /// Rewritten without its metadata.
        case stripped
        /// A readable image that couldn't be made clean within `maxBytes`: left as it was, and the caller must not queue it.
        case failed
    }

    /// Rewrites the image file at `url` without its metadata, in place. Every result is checked by reading it back.
    @discardableResult
    static func strip(at url: URL, maxBytes: Int64) -> Outcome {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil), CGImageSourceGetCount(source) >= 1,
              let type = CGImageSourceGetType(source) else { return .unreadable }
        let output = url.appendingPathExtension("strip")
        let stage = url.appendingPathExtension("stage")
        defer { try? FileManager.default.removeItem(at: output); try? FileManager.default.removeItem(at: stage) }
        let orientation = orientationOf(source)
        let lossless = copyLosslessly(source, type: type, orientation: orientation, stage: stage, to: output)
        guard (lossless && isClean(output)) || (redraw(source, type: type, to: output, maxBytes: maxBytes) && isClean(output)),
              let size = sizeOf(output), size > 0, size <= maxBytes else { return .failed }
        do {
            try FileManager.default.removeItem(at: url)
            try FileManager.default.moveItem(at: output, to: url)
            return .stripped
        } catch { return .failed }
    }

    /// Same compressed picture, no GPS, XMP, EXIF, TIFF, IPTC or maker notes. ImageIO won't copy and set the orientation in one
    /// step, so the metadata goes first and the one orientation number is put back on the clean copy.
    private static func copyLosslessly(_ source: CGImageSource, type: CFString, orientation: Int, stage: URL, to output: URL) -> Bool {
        let stripped = orientation == 1 ? output : stage
        guard let destination = CGImageDestinationCreateWithURL(stripped as CFURL, type, 1, nil) else { return false }
        let options: [CFString: Any] = [kCGImageMetadataShouldExcludeGPS: true, kCGImageMetadataShouldExcludeXMP: true]
        var error: Unmanaged<CFError>?
        guard CGImageDestinationCopyImageSource(destination, source, options as CFDictionary, &error) else { return false }
        if orientation == 1 { return true }
        guard let clean = CGImageSourceCreateWithURL(stage as CFURL, nil),
              let again = CGImageDestinationCreateWithURL(output as CFURL, type, 1, nil) else { return false }
        return CGImageDestinationCopyImageSource(again, clean, [kCGImageDestinationOrientation: orientation] as CFDictionary, &error)
    }

    /// True when reading `url` back shows no GPS, maker notes, IPTC or XMP, and nothing in TIFF or EXIF beyond the orientation, the
    /// resolution and the pixel size.
    static func isClean(_ url: URL) -> Bool {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil), CGImageSourceGetCount(source) >= 1,
              let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [String: Any] else { return false }
        let forbidden = ["{GPS}", "{IPTC}", "{ExifAux}", "{MakerApple}", "{MakerCanon}", "{MakerNikon}", "{MakerMinolta}", "{MakerFuji}",
                         "{MakerOlympus}", "{MakerPentax}", "{CIFF}", "{DNG}", "{Raw}"]
        guard !forbidden.contains(where: { properties[$0] != nil }) else { return false }
        let tiffAllowed: Set<String> = ["Orientation", "ResolutionUnit", "XResolution", "YResolution", "TileLength", "TileWidth"]
        let exifAllowed: Set<String> = ["ColorSpace", "ComponentsConfiguration", "ExifVersion", "FlashPixVersion", "PixelXDimension", "PixelYDimension", "SceneCaptureType"]
        let pngAllowed: Set<String> = ["Gamma", "InterlaceType", "XPixelsPerMeter", "YPixelsPerMeter", "sRGBIntent", "Chromaticities",
                                       "LoopCount", "DelayTime", "UnclampedDelayTime", "FrameInfoArray"]
        if let png = properties["{PNG}"] as? [String: Any], !Set(png.keys).isSubset(of: pngAllowed) { return false }
        if let tiff = properties["{TIFF}"] as? [String: Any], !Set(tiff.keys).isSubset(of: tiffAllowed) { return false }
        if let exif = properties["{Exif}"] as? [String: Any], !Set(exif.keys).isSubset(of: exifAllowed) { return false }
        if let metadata = CGImageSourceCopyMetadataAtIndex(source, 0, nil), hasOtherMetadata(metadata) { return false }
        return true
    }

    /// Any tag (XMP, IPTC, Photoshop ...) other than the two dictionaries checked above.
    private static func hasOtherMetadata(_ metadata: CGImageMetadata) -> Bool {
        guard let tags = CGImageMetadataCopyTags(metadata) as? [CGImageMetadataTag] else { return false }
        return tags.contains { tag in
            let prefix = CGImageMetadataTagCopyPrefix(tag) as String?
            return prefix != "tiff" && prefix != "exif"
        }
    }

    private static func sizeOf(_ url: URL) -> Int64? {
        (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?.int64Value
    }

    /// The picture drawn upright and compressed again, with no metadata at all.
    private static func redraw(_ source: CGImageSource, type: CFString, to output: URL, maxBytes: Int64) -> Bool {
        let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any]
        let width = (properties?[kCGImagePropertyPixelWidth] as? NSNumber)?.intValue ?? 0
        let height = (properties?[kCGImagePropertyPixelHeight] as? NSNumber)?.intValue ?? 0
        guard width > 0, height > 0 else { return false }
        let thumbnail: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: max(width, height),
        ]
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, thumbnail as CFDictionary) else { return false }
        for quality in [0.92, 0.8, 0.65] {
            try? FileManager.default.removeItem(at: output)
            guard let destination = CGImageDestinationCreateWithURL(output as CFURL, type, 1, nil)
                    ?? CGImageDestinationCreateWithURL(output as CFURL, "public.jpeg" as CFString, 1, nil) else { return false }
            CGImageDestinationAddImage(destination, image, [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary)
            guard CGImageDestinationFinalize(destination) else { return false }
            let size = (try? FileManager.default.attributesOfItem(atPath: output.path)[.size] as? NSNumber)?.int64Value ?? 0
            if size > 0, size <= maxBytes { return true }
        }
        return false
    }

    private static func orientationOf(_ source: CGImageSource) -> Int {
        let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any]
        let value = (properties?[kCGImagePropertyOrientation] as? NSNumber)?.intValue ?? 1
        return (1...8).contains(value) ? value : 1
    }
}
