// Draws QR codes with CoreImage: one "text" per stdin line (JSON string), one base64 PNG per stdout line.
import CoreImage
import Foundation
import ImageIO
import UniformTypeIdentifiers

let context = CIContext()
while let line = readLine() {
    let text = try! JSONDecoder().decode(String.self, from: Data(line.utf8))
    let filter = CIFilter(name: "CIQRCodeGenerator", parameters: ["inputMessage": Data(text.utf8), "inputCorrectionLevel": "M"])!
    let image = filter.outputImage!.transformed(by: CGAffineTransform(scaleX: 8, y: 8))
    let cg = context.createCGImage(image, from: image.extent)!
    let data = NSMutableData()
    let destination = CGImageDestinationCreateWithData(data, UTType.png.identifier as CFString, 1, nil)!
    CGImageDestinationAddImage(destination, cg, nil)
    CGImageDestinationFinalize(destination)
    print((data as Data).base64EncodedString())
}
