import AppKit

let dir = URL(fileURLWithPath: CommandLine.arguments[1])
try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
for size in [16, 32, 128, 256, 512] {
    for scale in [1, 2] {
        let n = size * scale
        let image = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: n, pixelsHigh: n,
            bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
            colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
        NSGraphicsContext.saveGraphicsState()
        NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: image)!
        let ctx = NSGraphicsContext.current!.cgContext
        ctx.scaleBy(x: CGFloat(n) / 1024, y: CGFloat(n) / 1024)
        let tile = NSBezierPath(roundedRect: NSRect(x: 86, y: 86, width: 852, height: 852), xRadius: 192, yRadius: 192)
        NSGradient(starting: NSColor(srgbRed: 0.63, green: 0.04, blue: 0.29, alpha: 1),
                   ending: NSColor(srgbRed: 1, green: 0.38, blue: 0.56, alpha: 1))!.draw(in: tile, angle: 65)
        NSColor.white.set()
        let band = NSBezierPath()
        band.appendArc(withCenter: NSPoint(x:512,y:505), radius: 255, startAngle: 0, endAngle: 180)
        band.lineWidth = 48
        band.stroke()
        for side in [false,true] {
            ctx.saveGState()
            if side { ctx.translateBy(x: 1024,y: 0); ctx.scaleBy(x: -1,y: 1) }
            NSBezierPath(roundedRect: NSRect(x:206,y:342,width:104,height:192), xRadius:35, yRadius:35).fill()
            let page = NSBezierPath()
            page.move(to: NSPoint(x:350,y:578))
            page.curve(to: NSPoint(x:492,y:532), controlPoint1:NSPoint(x:408,y:582), controlPoint2:NSPoint(x:460,y:568))
            page.line(to: NSPoint(x:492,y:268))
            page.curve(to: NSPoint(x:350,y:310), controlPoint1:NSPoint(x:447,y:303), controlPoint2:NSPoint(x:401,y:313))
            page.close()
            page.fill()
            ctx.restoreGState()
        }
        NSGraphicsContext.restoreGraphicsState()
        let suffix = scale == 2 ? "@2x" : ""
        let name = "icon_\(size)x\(size)\(suffix).png"
        try image.representation(using: .png, properties: [:])!.write(to: dir.appendingPathComponent(name))
    }
}
