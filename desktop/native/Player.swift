import Foundation
import AVFoundation

// One player, driven by the desktop UI thread. Duration probes are independent.
private var player: AVAudioPlayer?

@_cdecl("durationMs")
public func durationMs(_ file: UnsafePointer<CChar>) -> Int64 {
    let url = URL(fileURLWithPath: String(cString: file))
    guard let audio = try? AVAudioPlayer(contentsOf: url) else { return 0 }
    return Int64(audio.duration * 1000)
}

@_cdecl("openTrack")
public func openTrack(_ file: UnsafePointer<CChar>, _ offset: Int64, _ rate: Float) -> Int32 {
    player?.stop()
    let url = URL(fileURLWithPath: String(cString: file))
    guard let audio = try? AVAudioPlayer(contentsOf: url) else { return 0 }
    audio.enableRate = true
    audio.rate = rate
    audio.currentTime = Double(offset) / 1000
    player = audio
    return audio.play() ? 1 : 0
}

@_cdecl("positionMs")
public func positionMs() -> Int64 {
    guard let audio = player, audio.isPlaying else { return -1 }
    return Int64(audio.currentTime * 1000)
}

@_cdecl("stopTrack")
public func stopTrack() {
    player?.stop()
    player = nil
}
