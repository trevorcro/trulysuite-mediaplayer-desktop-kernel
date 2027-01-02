// truly_music on the iPhone and the Mac (2026-12-22, the user: the Music
// Player on an iPhone played to its own speaker, not the Kia over
// Bluetooth, and the car showed Apple Music's song, not ours).
//
// Moved out of All In One's AppDelegate.swift (TrulyNowPlaying), which the
// Media Player app never had. Channel `trulysuite/music`, the same one the
// Android side answers:
//   nowPlaying {title, artist, duration (ms), position (ms), playing, art}
//   clearNowPlaying
// and back to Dart: `command` {action: toggle|next|previous|stop|seek, ms},
// and on the iPhone also interrupted|soundBack.
//
// While a song plays the audio session is Playback with no options, made
// active: the sound goes where the phone's route says (a car, headphones,
// AirPlay), the lock screen, the car's screen and Control Center show it,
// and it takes over from Apple Music (not mixed with it).
import AVFoundation
import MediaPlayer

#if os(iOS)
import Flutter
import UIKit
#else
import FlutterMacOS
import AppKit
#endif

public class TrulyMusicPlugin: NSObject, FlutterPlugin {
  private var channel: FlutterMethodChannel?
  private var commandsReady = false

  public static func register(with registrar: FlutterPluginRegistrar) {
    #if os(iOS)
    let messenger = registrar.messenger()
    #else
    let messenger = registrar.messenger
    #endif
    let channel = FlutterMethodChannel(name: "trulysuite/music", binaryMessenger: messenger)
    let instance = TrulyMusicPlugin()
    instance.channel = channel
    registrar.addMethodCallDelegate(instance, channel: channel)
    #if os(iOS)
    NotificationCenter.default.addObserver(
      instance, selector: #selector(interrupted(_:)),
      name: AVAudioSession.interruptionNotification, object: nil)
    #endif
  }

  #if os(iOS)
  /// The iPhone took the sound away (a call, the camera recording a video)
  /// and gives it back. The song is stopped by the phone itself, which
  /// nobody else tells the player: its button stayed on pause and took two
  /// taps (the user, 2026-12-31).
  @objc private func interrupted(_ note: Notification) {
    guard let raw = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
      let type = AVAudioSession.InterruptionType(rawValue: raw)
    else { return }
    if type == .began {
      send("interrupted")
      return
    }
    let options = AVAudioSession.InterruptionOptions(
      rawValue: note.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0)
    if options.contains(.shouldResume) { send("soundBack") }
  }
  #endif

  public func handle(_ call: FlutterMethodCall, result: @escaping FlutterResult) {
    switch call.method {
    case "nowPlaying":
      show(call.arguments as? [String: Any] ?? [:])
      result(nil)
    case "clearNowPlaying":
      MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
      MPNowPlayingInfoCenter.default().playbackState = .stopped
      result(nil)
    default:
      // Android's own calls (play, equalizer, delete...) have no iPhone
      // side: the songs play through audioplayers there.
      result(FlutterMethodNotImplemented)
    }
  }

  private func send(_ action: String, _ extra: [String: Any] = [:]) {
    var args: [String: Any] = ["action": action]
    for (k, v) in extra { args[k] = v }
    DispatchQueue.main.async { self.channel?.invokeMethod("command", arguments: args) }
  }

  private func readyCommands() {
    if commandsReady { return }
    commandsReady = true
    let center = MPRemoteCommandCenter.shared()
    center.playCommand.isEnabled = true
    center.pauseCommand.isEnabled = true
    center.togglePlayPauseCommand.isEnabled = true
    center.nextTrackCommand.isEnabled = true
    center.previousTrackCommand.isEnabled = true
    center.stopCommand.isEnabled = true
    center.changePlaybackPositionCommand.isEnabled = true
    center.playCommand.addTarget { [weak self] _ in self?.send("toggle"); return .success }
    center.pauseCommand.addTarget { [weak self] _ in self?.send("toggle"); return .success }
    center.togglePlayPauseCommand.addTarget { [weak self] _ in self?.send("toggle"); return .success }
    center.nextTrackCommand.addTarget { [weak self] _ in self?.send("next"); return .success }
    center.previousTrackCommand.addTarget { [weak self] _ in self?.send("previous"); return .success }
    center.stopCommand.addTarget { [weak self] _ in self?.send("stop"); return .success }
    center.changePlaybackPositionCommand.addTarget { [weak self] event in
      guard let e = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
      self?.send("seek", ["ms": Int(e.positionTime * 1000)])
      return .success
    }
  }

  private func show(_ args: [String: Any]) {
    let playing = args["playing"] as? Bool ?? false
    #if os(iOS)
    if playing {
      // Playback, no mixing: on with the screen locked or the ringer
      // switch on silent, through the route the phone chose (Bluetooth,
      // CarPlay, headphones), and Apple Music stops for it.
      let session = AVAudioSession.sharedInstance()
      try? session.setCategory(.playback, mode: .default, options: [])
      try? session.setActive(true)
      UIApplication.shared.beginReceivingRemoteControlEvents()
    }
    #endif
    readyCommands()
    let duration = (args["duration"] as? NSNumber)?.doubleValue ?? 0
    let position = (args["position"] as? NSNumber)?.doubleValue ?? 0
    var info: [String: Any] = [
      MPMediaItemPropertyTitle: args["title"] as? String ?? "",
      MPMediaItemPropertyArtist: args["artist"] as? String ?? "",
      MPMediaItemPropertyPlaybackDuration: duration / 1000,
      MPNowPlayingInfoPropertyElapsedPlaybackTime: position / 1000,
      MPNowPlayingInfoPropertyPlaybackRate: playing ? 1.0 : 0.0,
      MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.audio.rawValue,
    ]
    if let art = args["art"] as? FlutterStandardTypedData {
      #if os(iOS)
      if let image = UIImage(data: art.data) {
        info[MPMediaItemPropertyArtwork] = MPMediaItemArtwork(boundsSize: image.size) { _ in image }
      }
      #else
      if let image = NSImage(data: art.data) {
        info[MPMediaItemPropertyArtwork] = MPMediaItemArtwork(boundsSize: image.size) { _ in image }
      }
      #endif
    }
    MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    MPNowPlayingInfoCenter.default().playbackState = playing ? .playing : .paused
  }
}
