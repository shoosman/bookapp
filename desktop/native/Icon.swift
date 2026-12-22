import AppKit

let source = URL(fileURLWithPath: CommandLine.arguments[1])
let dir = URL(fileURLWithPath: CommandLine.arguments[2])
guard let file = CGImageSourceCreateWithURL(source as CFURL, nil),
      let image = CGImageSourceCreateImageAtIndex(file, 0, nil) else {
    fatalError("Cannot load icon artwork")
}

// Keep the supplied tile centered. The transparent margins on the original
// 1254 px canvas are asymmetric. Leave 4 px for the antialiased edge.
let artwork = CGRect(x: 57, y: 69, width: 1130, height: 1130)
guard image.width == 1254, image.height == 1254,
      let tile = image.cropping(to: artwork) else {
    fatalError("Check icon bounds after changing the master artwork")
}
try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
for size in [16, 32, 128, 256, 512] {
    for scale in [1, 2] {
        let n = size * scale
        let bitmap = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: n, pixelsHigh: n,
            bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
            colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
        let ctx = NSGraphicsContext(bitmapImageRep: bitmap)!.cgContext
        let canvas = CGRect(x: 0, y: 0, width: CGFloat(n), height: CGFloat(n))
        let margin = (CGFloat(n) * 0.095).rounded()
        ctx.clear(canvas)
        ctx.interpolationQuality = .high
        ctx.draw(tile, in: canvas.insetBy(dx: margin, dy: margin))
        let suffix = scale == 2 ? "@2x" : ""
        let name = "icon_\(size)x\(size)\(suffix).png"
        try bitmap.representation(using: .png, properties: [:])!.write(to: dir.appendingPathComponent(name))
    }
}
