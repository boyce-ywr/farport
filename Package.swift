// swift-tools-version: 6.0
import PackageDescription
import Foundation

let rdpLibrary = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent(".build/rdp-core").path

let package = Package(
    name: "SSHWorkbench",
    platforms: [.macOS(.v14)],
    products: [
        .executable(name: "SSHWorkbench", targets: ["WorkbenchApp"]),
        .executable(name: "workbench-askpass", targets: ["WorkbenchAskpass"]),
        .executable(name: "workbench-check", targets: ["WorkbenchCheck"]),
        .executable(name: "workbench-tests", targets: ["WorkbenchCoreTests"]),
        .executable(name: "workbench-attachment-check", targets: ["WorkbenchAttachmentCheck"]),
        .library(name: "WorkbenchCore", targets: ["WorkbenchCore"])
    ],
    dependencies: [
        .package(path: ".build/swiftterm")
    ],
    targets: [
        .target(name: "WorkbenchCore", resources: [.copy("Resources/en.json")]),
        .target(name: "OpenSSHBackend", dependencies: ["WorkbenchCore"], resources: [.copy("Resources")]),
        .systemLibrary(name: "CFarportRDP"),
        .target(name: "RemoteDesktop", dependencies: ["WorkbenchCore", "CFarportRDP"], linkerSettings: [
            .unsafeFlags(["-L", rdpLibrary]), .linkedLibrary("farport_rdp_core"), .linkedLibrary("z"), .linkedLibrary("iconv"),
            .linkedFramework("Security"), .linkedFramework("CoreFoundation"), .linkedFramework("SystemConfiguration")
        ]),
        .executableTarget(name: "WorkbenchApp", dependencies: ["WorkbenchCore", "OpenSSHBackend", "RemoteDesktop", .product(name: "SwiftTerm", package: "swiftterm")]),
        .executableTarget(name: "WorkbenchAskpass", dependencies: ["WorkbenchCore"]),
        .executableTarget(name: "WorkbenchCheck", dependencies: ["WorkbenchCore", "OpenSSHBackend"]),
        .executableTarget(name: "WorkbenchAttachmentCheck", dependencies: ["WorkbenchCore", "OpenSSHBackend"]),
        .executableTarget(name: "WorkbenchCoreTests", dependencies: ["WorkbenchCore", "OpenSSHBackend", "RemoteDesktop"], path: "Tests/WorkbenchCoreTests", exclude: ["agent_session_listing_checks.py", "docker_engine_identity_fixture.py"])
    ],
    swiftLanguageModes: [.v5]
)
