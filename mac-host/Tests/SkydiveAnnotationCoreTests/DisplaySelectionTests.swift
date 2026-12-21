import XCTest
@testable import SkydiveAnnotationCore

final class DisplaySelectionTests: XCTestCase {
    private func makeDisplay(
        id: UInt32,
        index: Int,
        name: String,
        width: Int = 1920,
        height: Int = 1080,
        isMain: Bool = false,
        isBuiltin: Bool = false,
        isMarkedVirtual: Bool = false
    ) -> DisplayDescriptor {
        let (kind, isVirtual) = DisplaySelectionPolicy.classifyKind(
            name: name,
            isBuiltin: isBuiltin,
            isMarkedVirtual: isMarkedVirtual
        )
        return DisplayDescriptor(
            id: id,
            index: index,
            name: name,
            width: width,
            height: height,
            isMain: isMain,
            isBuiltin: isBuiltin,
            isVirtual: isVirtual,
            kind: kind
        )
    }

    func testClassifyPhysicalAndVirtualDisplays() {
        let builtin = DisplaySelectionPolicy.classifyKind(name: "Built-in Retina Display", isBuiltin: true)
        XCTAssertEqual(builtin.kind, .builtin)
        XCTAssertFalse(builtin.isVirtual)

        let external = DisplaySelectionPolicy.classifyKind(name: "DELL U2723QE", isBuiltin: false)
        XCTAssertEqual(external.kind, .physical)
        XCTAssertFalse(external.isVirtual)

        let agentScreen = DisplaySelectionPolicy.classifyKind(name: "Agent Screen 4", isBuiltin: false)
        XCTAssertEqual(agentScreen.kind, .virtual)
        XCTAssertTrue(agentScreen.isVirtual)

        let betterDisplay = DisplaySelectionPolicy.classifyKind(name: "BetterDisplay Dummy 16:9", isBuiltin: false)
        XCTAssertEqual(betterDisplay.kind, .virtual)
        XCTAssertTrue(betterDisplay.isVirtual)

        let unknown = DisplaySelectionPolicy.classifyKind(name: "", isBuiltin: false, vendorNumber: nil, modelNumber: nil)
        XCTAssertEqual(unknown.kind, .unknown)
        XCTAssertFalse(unknown.isVirtual)
    }

    func testAutomaticSelectionPrefersPhysicalEvenWhenVirtualIsIndexZero() {
        let virtualFirst = makeDisplay(id: 400, index: 0, name: "Agent Screen 4", isMain: false, isBuiltin: false)
        let builtinSecond = makeDisplay(id: 1, index: 1, name: "Built-in Retina Display", width: 3024, height: 1964, isMain: true, isBuiltin: true)

        let sorted = DisplaySelectionPolicy.sortForPresentation([virtualFirst, builtinSecond])
        XCTAssertEqual(sorted.map(\.id), [1, 400])

        let resolved = DisplaySelectionPolicy.resolveTarget(
            displays: sorted,
            request: .automatic,
            previousActiveId: nil
        )
        XCTAssertEqual(resolved?.id, 1)
    }

    func testExplicitUserSelectionCanPickVirtualOrPhysicalById() {
        let builtin = makeDisplay(id: 1, index: 0, name: "Built-in Retina Display", isMain: true, isBuiltin: true)
        let agentScreen = makeDisplay(id: 400, index: 1, name: "Agent Screen 4")

        let pickedVirtual = DisplaySelectionPolicy.resolveTarget(
            displays: [builtin, agentScreen],
            request: .byDisplayId(400),
            previousActiveId: 1
        )
        XCTAssertEqual(pickedVirtual?.id, 400)

        let pickedPhysical = DisplaySelectionPolicy.resolveTarget(
            displays: [builtin, agentScreen],
            request: .byDisplayId(1),
            previousActiveId: 400
        )
        XCTAssertEqual(pickedPhysical?.id, 1)
    }

    func testTopologyChangeFallsBackWhenSelectedDisplayDisappears() {
        let builtin = makeDisplay(id: 1, index: 0, name: "Built-in Retina Display", isMain: true, isBuiltin: true)
        let external = makeDisplay(id: 20, index: 1, name: "Studio Display", width: 5120, height: 2880)
        let agentScreen = makeDisplay(id: 400, index: 2, name: "Agent Screen 4")

        // User explicitly selected external display (id=20), then external display is unplugged
        let remaining = DisplaySelectionPolicy.sortForPresentation([agentScreen, builtin])
        let fallback = DisplaySelectionPolicy.resolveTarget(
            displays: remaining,
            request: .byDisplayId(external.id),
            previousActiveId: external.id
        )
        XCTAssertEqual(fallback?.id, 1)
    }

    func testAutomaticFallbackWhenOnlyVirtualDisplayExists() {
        let agentScreen = makeDisplay(id: 400, index: 0, name: "Agent Screen 4", isMain: true)
        let resolved = DisplaySelectionPolicy.resolveTarget(
            displays: [agentScreen],
            request: .automatic,
            previousActiveId: nil
        )
        XCTAssertEqual(resolved?.id, 400)
    }

    func testExplicitCliIndexRespectedAndClampedSafely() {
        let d0 = makeDisplay(id: 400, index: 0, name: "Agent Screen 4")
        let d1 = makeDisplay(id: 1, index: 1, name: "Built-in Retina Display", isMain: true, isBuiltin: true)
        let sorted = DisplaySelectionPolicy.sortForPresentation([d0, d1])

        // Even though sorted puts id=1 first, --display 0 still resolves raw index 0 (id=400)
        let byIdx0 = DisplaySelectionPolicy.resolveTarget(displays: sorted, request: .byIndex(0))
        XCTAssertEqual(byIdx0?.id, 400)

        // Out-of-range index clamps cleanly to last raw index
        let clamped = DisplaySelectionPolicy.resolveTarget(displays: sorted, request: .byIndex(99))
        XCTAssertEqual(clamped?.id, 1)
    }

    func testWirePayloadSerialization() {
        let builtin = makeDisplay(id: 1, index: 0, name: "Built-in Retina Display", width: 3024, height: 1964, isMain: true, isBuiltin: true)
        let snapshot = DisplayCatalogSnapshot(
            displays: [builtin],
            activeDisplayId: 1,
            revision: 3,
            reason: "user_select"
        )
        let payload = snapshot.toWirePayload()
        XCTAssertEqual(payload["type"] as? String, "displays")
        XCTAssertEqual(payload["activeDisplayId"] as? UInt32, 1)
        XCTAssertEqual(payload["revision"] as? UInt64, 3)
        XCTAssertEqual(payload["reason"] as? String, "user_select")
        let list = payload["displays"] as? [[String: Any]]
        XCTAssertEqual(list?.count, 1)
        XCTAssertEqual(list?.first?["kind"] as? String, "builtin")
    }

    func testMapNormalizedPointAcrossSecondaryNegativeOriginDisplay() {
        // Secondary external monitor arranged to the left of main display: origin (-1920, -200), size 1920x1080
        let center = DisplaySelectionPolicy.mapNormalizedPoint(
            normalizedX: 0.5,
            normalizedY: 0.5,
            boundsOriginX: -1920,
            boundsOriginY: -200,
            boundsWidth: 1920,
            boundsHeight: 1080
        )
        XCTAssertNotNil(center)
        XCTAssertEqual(center!.x, -1920.0 + 0.5 * 1919.0, accuracy: 0.001)
        XCTAssertEqual(center!.y, -200.0 + 0.5 * 1079.0, accuracy: 0.001)

        // Clamping out-of-range coordinates safely within target display bounds
        let clamped = DisplaySelectionPolicy.mapNormalizedPoint(
            normalizedX: -0.5,
            normalizedY: 2.0,
            boundsOriginX: 1440,
            boundsOriginY: 0,
            boundsWidth: 2560,
            boundsHeight: 1440
        )
        XCTAssertEqual(clamped?.x, 1440.0)
        XCTAssertEqual(clamped?.y, 1439.0)

        // Reject NaN and invalid zero-sized bounds
        XCTAssertNil(DisplaySelectionPolicy.mapNormalizedPoint(
            normalizedX: .nan, normalizedY: 0.5,
            boundsOriginX: 0, boundsOriginY: 0, boundsWidth: 1920, boundsHeight: 1080
        ))
        XCTAssertNil(DisplaySelectionPolicy.mapNormalizedPoint(
            normalizedX: 0.5, normalizedY: 0.5,
            boundsOriginX: 0, boundsOriginY: 0, boundsWidth: 0, boundsHeight: 1080
        ))
    }
}
