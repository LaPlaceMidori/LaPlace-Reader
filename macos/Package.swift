// swift-tools-version: 6.2
import PackageDescription

let package = Package(
    name: "LaPlaceReader",
    defaultLocalization: "zh-Hans",
    platforms: [
        .macOS(.v26)
    ],
    products: [
        .library(
            name: "LaPlaceCore",
            targets: ["LaPlaceCore"]
        ),
        .library(
            name: "LaPlaceEngine",
            targets: ["LaPlaceEngine"]
        ),
        .library(
            name: "LaPlaceServices",
            targets: ["LaPlaceServices"]
        ),
        .executable(
            name: "LaPlaceApp",
            targets: ["LaPlaceApp"]
        )
    ],
    dependencies: [
        .package(path: "../../LaPlace-DesignSystem/apple")
    ],
    targets: [
        .target(
            name: "LaPlaceCore",
            path: "Sources/LaPlaceCore",
            linkerSettings: [
                .linkedLibrary("sqlite3")
            ]
        ),
        .target(
            name: "LaPlaceEngine",
            dependencies: ["LaPlaceCore"],
            path: "Sources/LaPlaceEngine",
            linkerSettings: [
                .linkedLibrary("z")
            ]
        ),
        .target(
            name: "LaPlaceServices",
            dependencies: ["LaPlaceCore", "LaPlaceEngine"],
            path: "Sources/LaPlaceServices"
        ),
        .executableTarget(
            name: "LaPlaceApp",
            dependencies: [
                "LaPlaceCore",
                "LaPlaceEngine",
                "LaPlaceServices",
                .product(name: "LaPlaceUI", package: "apple")
            ],
            path: "Sources/LaPlaceApp"
        ),
        .testTarget(
            name: "LaPlaceTests",
            dependencies: ["LaPlaceCore", "LaPlaceEngine", "LaPlaceServices"],
            path: "Tests/LaPlaceTests"
        )
    ],
    swiftLanguageModes: [.v5]
)
