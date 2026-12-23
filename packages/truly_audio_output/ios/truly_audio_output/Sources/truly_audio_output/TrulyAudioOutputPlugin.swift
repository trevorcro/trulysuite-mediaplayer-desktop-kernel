// Where the sound plays on an iPhone (2026-12-22, the user: the Music
// Player played to the phone's speaker with the Kia connected; "Let user
// select where to route to, do this on all platforms."): iOS's own route
// picker, the AirPlay sheet that lists the iPhone, headphones, Bluetooth
// cars and speakers, and AirPlay.
//
// Channel `trulysuite/audio_output`, method `pick` answers "switcher" once
// the sheet is asked for, "none" when there is no window to show it from.
// AVRoutePickerView has no call to open it, so one is put in the window
// (tiny and clear, so nothing shows) and its own button is pressed.
import AVKit
import Flutter
import UIKit

public class TrulyAudioOutputPlugin: NSObject, FlutterPlugin {
  private var picker: AVRoutePickerView?

  public static func register(with registrar: FlutterPluginRegistrar) {
    let channel = FlutterMethodChannel(name: "trulysuite/audio_output",
                                       binaryMessenger: registrar.messenger())
    registrar.addMethodCallDelegate(TrulyAudioOutputPlugin(), channel: channel)
  }

  public func handle(_ call: FlutterMethodCall, result: @escaping FlutterResult) {
    switch call.method {
    case "pick":
      result(pick() ? "switcher" : "none")
    default:
      result(FlutterMethodNotImplemented)
    }
  }

  private func window() -> UIWindow? {
    let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
    for scene in scenes where scene.activationState == .foregroundActive {
      if let w = scene.windows.first(where: { $0.isKeyWindow }) ?? scene.windows.first { return w }
    }
    return scenes.first?.windows.first
  }

  private func pick() -> Bool {
    guard let window = window() else { return false }
    let view = picker ?? AVRoutePickerView(frame: CGRect(x: 0, y: 0, width: 1, height: 1))
    picker = view
    view.alpha = 0.01
    view.prioritizesVideoDevices = false
    if view.superview !== window { window.addSubview(view) }
    guard let button = view.subviews.compactMap({ $0 as? UIButton }).first else { return false }
    button.sendActions(for: .touchUpInside)
    return true
  }
}
