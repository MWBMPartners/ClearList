//
//  ServicesPhotoRedactionPainter.swift
//  Clearlist
//
//  The Core Graphics half of photo redaction (GDPR sweep DV-02; IMAGE_REDACTION.md §3): fills each padded box
//  black and draws the placeholder in white on a copy of the bitmap. No UIKit and no Vision, so the same code
//  runs under swiftc for the real-pixel check; the app passes `UIFont.monospacedSystemFont(…, .bold)` as the font.
//

import Foundation
import CoreGraphics
import CoreText

nonisolated enum RedactionPainter {

    /// Width of `text` in `font`'s typographic bounds.
    static func width(of text: String, font: CTFont) -> CGFloat {
        let line = CTLineCreateWithAttributedString(attributed(text, font))
        return CGFloat(CTLineGetTypographicBounds(line, nil, nil, nil))
    }

    /// Whether the font chain can draw the label's brackets (the cascade counts).
    static func bracketsAvailable(font: CTFont) -> Bool {
        for scalar in ["⟦", "⟧"] {
            let fallback = CTFontCreateForString(font, scalar as CFString, CFRange(location: 0, length: 1))
            var glyph = CGGlyph(0)
            var unit = UniChar(scalar.utf16.first!)
            guard CTFontGetGlyphsForCharacters(fallback, &unit, &glyph, 1), glyph != 0 else { return false }
        }
        return true
    }

    private static func attributed(_ text: String, _ font: CTFont) -> CFAttributedString {
        let attributes: [CFString: Any] = [kCTFontAttributeName: font,
                                           kCTForegroundColorFromContextAttributeName: true]
        return CFAttributedStringCreate(nil, text as CFString, attributes as CFDictionary)
    }

    /// A copy of `base` with every shape filled `#000000` (no blending, no antialiasing at the edges, clipped to
    /// the photo) and its label drawn on top in white. Shapes are in pixels with a top-left origin. nil when the
    /// context can't be made.
    static func paint(_ base: CGImage, shapes: [PaintShape], font: (CGFloat) -> CTFont) -> CGImage? {
        let width = base.width, height = base.height
        guard let space = CGColorSpace(name: CGColorSpace.sRGB),
              let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: space,
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
        let bounds = CGRect(x: 0, y: 0, width: width, height: height)
        context.draw(base, in: bounds)
        let flipped = { (p: CGPoint) in CGPoint(x: p.x, y: CGFloat(height) - p.y) }

        context.setBlendMode(.copy)
        context.setShouldAntialias(false)
        context.setAllowsAntialiasing(false)
        context.setFillColor(CGColor(srgbRed: 0, green: 0, blue: 0, alpha: 1))
        for shape in shapes {
            guard let first = shape.polygon.first else { continue }
            context.saveGState()
            context.clip(to: bounds)
            context.beginPath()
            context.move(to: flipped(first))
            shape.polygon.dropFirst().forEach { context.addLine(to: flipped($0)) }
            context.closePath()
            context.fillPath()
            context.restoreGState()
        }

        context.setBlendMode(.normal)
        context.setAllowsAntialiasing(true)
        context.setShouldAntialias(true)
        context.setFillColor(CGColor(srgbRed: 1, green: 1, blue: 1, alpha: 1))
        for shape in shapes {
            guard let label = shape.label else { continue }
            let line = CTLineCreateWithAttributedString(attributed(label.text, font(label.fontSize)))
            var ascent: CGFloat = 0, descent: CGFloat = 0
            let textWidth = CGFloat(CTLineGetTypographicBounds(line, &ascent, &descent, nil))
            context.saveGState()
            context.clip(to: bounds)
            let centre = flipped(label.centre)
            context.translateBy(x: centre.x, y: centre.y)
            context.rotate(by: -label.angle)
            context.textPosition = CGPoint(x: -textWidth / 2, y: -(ascent - descent) / 2)
            CTLineDraw(line, context)
            context.restoreGState()
        }
        return context.makeImage()
    }
}
