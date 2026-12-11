// swift-tools-version: 6.0
// Module package. It must not depend on another module package (SPEC §2 principle 2);
// allowed dependencies: Core, Sync, UI, Shared, Contract.
import PackageDescription

let package = Package(
    name: "Maintenance",
    platforms: [.iOS(.v17)],
    products: [.library(name: "Maintenance", targets: ["Maintenance"])],
    dependencies: [
        .package(path: "../Core"),
        .package(path: "../Contract"),
        .package(path: "../NestlyUI"),
    ],
    targets: [
        .target(
            name: "Maintenance",
            dependencies: [
                "Contract",
                .product(name: "Sync", package: "Core"),
                .product(name: "NestlyUI", package: "NestlyUI"),
            ]
        )
    ]
)
