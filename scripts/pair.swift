import AppKit
import CoreImage

// Render locally with a white quiet zone and integer scaling. The credential
// arrives over stdin, never via a terminal argument, a file or the clipboard.
func makeImage(_ payload: Data) -> CGImage? {
    guard !payload.isEmpty, let filter = CIFilter(name: "CIQRCodeGenerator") else { return nil }
    filter.setValue(payload, forKey: "inputMessage")
    filter.setValue("M", forKey: "inputCorrectionLevel")
    guard let code = filter.outputImage,
          let raw = code.cgImage ?? CIContext().createCGImage(code, from: code.extent) else { return nil }
    let scale = 396 / (raw.width + 8)
    let side = (raw.width + 8) * scale
    guard scale > 0, let canvas = CGContext(data: nil, width: side, height: side,
        bitsPerComponent: 8, bytesPerRow: side, space: CGColorSpaceCreateDeviceGray(),
        bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return nil }
    canvas.interpolationQuality = .none
    canvas.setFillColor(gray: 1, alpha: 1)
    canvas.fill(CGRect(x: 0, y: 0, width: side, height: side))
    canvas.draw(raw, in: CGRect(x: 4 * scale, y: 4 * scale,
                                width: raw.width * scale, height: raw.height * scale))
    return canvas.makeImage()
}

final class Pairing: NSObject, NSApplicationDelegate, NSWindowDelegate {
    let bitmap: CGImage
    init(bitmap: CGImage) { self.bitmap = bitmap }

    let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 456, height: 556),
                          styleMask: [.titled, .closable], backing: .buffered, defer: false)
    let countdown = NSTextField(labelWithString: "")
    let expiry = Date().addingTimeInterval(90)

    func applicationDidFinishLaunching(_ notification: Notification) {
        window.title = "Agenda"
        window.delegate = self
        window.isReleasedWhenClosed = false
        window.sharingType = .none
        window.isRestorable = false
        window.center()

        let title = NSTextField(labelWithString: "Scan with Agenda on your Light Phone")
        title.font = .systemFont(ofSize: 20, weight: .semibold)
        let view = NSImageView()
        view.image = NSImage(cgImage: bitmap, size: NSSize(width: bitmap.width, height: bitmap.height))
        view.imageScaling = .scaleNone
        let done = NSButton(title: "Hide and Quit", target: self, action: #selector(quit))
        done.keyEquivalent = "\r"
        update()
        let stack = NSStackView(views: [title, view, countdown, done])
        stack.orientation = .vertical
        stack.alignment = .centerX
        stack.spacing = 16
        stack.translatesAutoresizingMaskIntoConstraints = false
        let content = window.contentView!
        content.addSubview(stack)
        stack.centerXAnchor.constraint(equalTo: content.centerXAnchor).isActive = true
        stack.centerYAnchor.constraint(equalTo: content.centerYAnchor).isActive = true
        Timer.scheduledTimer(timeInterval: 1, target: self,
                             selector: #selector(update), userInfo: nil, repeats: true)
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    @objc func update() {
        let seconds = Int(ceil(expiry.timeIntervalSinceNow))
        if seconds <= 0 { quit(); return }
        countdown.stringValue = "Keep this code private. Hiding in \(seconds) seconds."
    }

    @objc func quit() { NSApp.terminate(nil) }
    func applicationDidResignActive(_ notification: Notification) { quit() }
    func windowWillClose(_ notification: Notification) { quit() }
}

guard let bitmap = makeImage(FileHandle.standardInput.readDataToEndOfFile()) else { exit(1) }
if CommandLine.arguments.contains("--check") { exit(0) }
let app = NSApplication.shared
let pairing = Pairing(bitmap: bitmap)
app.delegate = pairing
app.setActivationPolicy(.regular)
app.run()
