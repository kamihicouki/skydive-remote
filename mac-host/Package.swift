// swift-tools-version: 5.10
import PackageDescription

let package = Package(
    name: "SkydiveMacHost",
    platforms: [
        .macOS(.v14)
    ],
    products: [
        .library(name: "SkydiveAnnotationCore", targets: ["SkydiveAnnotationCore"]),
        .executable(name: "skydive-mac-host", targets: ["SkydiveMacHost"])
    ],
    targets: [
        .target(
            name: "SkydiveAnnotationCore",
            path: "Sources/SkydiveAnnotationCore"
        ),
        .executableTarget(
            name: "SkydiveMacHost",
            dependencies: ["SkydiveAnnotationCore"],
            path: "Sources/SkydiveMacHost"
        ),
        .testTarget(
            name: "SkydiveAnnotationCoreTests",
            dependencies: ["SkydiveAnnotationCore"],
            path: "Tests/SkydiveAnnotationCoreTests"
        )
    ]
)
