// swift-tools-version: 5.10
import PackageDescription

let package = Package(
    name: "SkydiveMacHost",
    platforms: [
        .macOS(.v14)
    ],
    products: [
        .executable(name: "skydive-mac-host", targets: ["SkydiveMacHost"])
    ],
    targets: [
        .executableTarget(
            name: "SkydiveMacHost",
            path: "Sources/SkydiveMacHost"
        )
    ]
)
