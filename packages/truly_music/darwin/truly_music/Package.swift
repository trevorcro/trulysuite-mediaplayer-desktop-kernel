// swift-tools-version: 5.9
// truly_music on the iPhone and the Mac (2026-12-22): the song on the lock
// screen, the car's screen and Control Center, and their buttons
// (TrulyMusicPlugin).
import PackageDescription

let package = Package(
    name: "truly_music",
    platforms: [
        .iOS("15.0"),
        .macOS("12.0"),
    ],
    products: [
        .library(name: "truly-music", targets: ["truly_music"])
    ],
    dependencies: [],
    targets: [
        .target(
            name: "truly_music",
            dependencies: [],
            resources: [
                .process("PrivacyInfo.xcprivacy")
            ]
        )
    ]
)
