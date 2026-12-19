import XCTest
import Foundation
@testable import SkydiveAnnotationCore

final class SetupAndMicSwitchTests: XCTestCase {

    // MARK: - DynamicMicSwitchPolicy Tests

    func testDynamicMicSwitchBasicLifecycle() {
        let policy = DynamicMicSwitchPolicy(restoreHoldMs: 450)
        XCTAssertEqual(policy.state, .idle)
        XCTAssertFalse(policy.isSwitched)

        // 1. PTT pressed while MacBook Mic (101) is active -> switch to BlackHole (202)
        XCTAssertEqual(
            policy.onPttActivated(currentDefaultInputID: 101, virtualInputID: 202),
            .switchToDevice(202)
        )
        XCTAssertTrue(policy.isSwitched)

        // 2. Duplicate activation while already switched -> no-op
        XCTAssertEqual(
            policy.onPttActivated(currentDefaultInputID: 202, virtualInputID: 202),
            .none
        )

        // 3. PTT released -> schedule restore after 450 ms
        XCTAssertEqual(
            policy.onPttReleased(nowMs: 1000),
            .scheduleRestore(delayMs: 450)
        )
        XCTAssertTrue(policy.isSwitched)

        // 4. Timer fires early -> reschedule remaining
        XCTAssertEqual(
            policy.onRestoreTimerFired(nowMs: 1200),
            .scheduleRestore(delayMs: 250)
        )

        // 5. Timer fires at deadline -> restore original mic (101)
        XCTAssertEqual(
            policy.onRestoreTimerFired(nowMs: 1450),
            .restoreToDevice(101)
        )
        XCTAssertEqual(policy.state, .idle)
        XCTAssertFalse(policy.isSwitched)
    }

    func testDynamicMicSwitchCancelsRestoreOnRapidRepress() {
        let policy = DynamicMicSwitchPolicy(restoreHoldMs: 450)
        XCTAssertEqual(policy.onPttActivated(currentDefaultInputID: 101, virtualInputID: 202), .switchToDevice(202))
        XCTAssertEqual(policy.onPttReleased(nowMs: 2000), .scheduleRestore(delayMs: 450))

        // Re-pressed within hold window -> cancels restore and stays on virtual mic
        XCTAssertEqual(
            policy.onPttActivated(currentDefaultInputID: 202, virtualInputID: 202),
            .cancelPendingRestore
        )
        XCTAssertEqual(policy.state, .switched(previousDeviceID: 101, virtualDeviceID: 202))

        // Force restore on disconnect -> immediately restores 101
        XCTAssertEqual(policy.onForceRestore(), .restoreToDevice(101))
        XCTAssertEqual(policy.state, .idle)
    }

    func testDynamicMicSwitchSkipsWhenVirtualMicAlreadyDefault() {
        let policy = DynamicMicSwitchPolicy(restoreHoldMs: 450)
        // User manually selected BlackHole (202) already -> do not hijack or restore
        XCTAssertEqual(policy.onPttActivated(currentDefaultInputID: 202, virtualInputID: 202), .none)
        XCTAssertEqual(policy.state, .idle)
        XCTAssertEqual(policy.onPttReleased(nowMs: 1000), .none)
        XCTAssertEqual(policy.onForceRestore(), .none)
    }

    // MARK: - SetupPairingBuilder Tests

    func testClassifyEndpointsPrioritizesEn0AndSeparatesTailscale() {
        let summary = SetupPairingBuilder.classifyEndpoints([
            "utun4: 100.98.12.34",
            "bridge0: 192.168.64.1",
            "en0: 192.168.1.42",
            "lo0: 127.0.0.1"
        ])
        XCTAssertEqual(summary.primaryLanIP, "192.168.1.42")
        XCTAssertEqual(summary.tailscaleIP, "100.98.12.34")
    }

    func testMakeSetupURLAndDeepLink() {
        let setupUrl = SetupPairingBuilder.makeSetupURL(hostIP: "192.168.1.42", setupPort: 8788, token: "sec123")
        XCTAssertEqual(setupUrl, "http://192.168.1.42:8788/setup?t=sec123")

        let deepLink = SetupPairingBuilder.makePairingDeepLink(
            lanHost: "192.168.1.42",
            tailscaleHost: "100.98.12.34",
            wsPort: 8787,
            token: "sec123",
            hostName: "MacBook Air"
        )
        XCTAssertTrue(deepLink.hasPrefix("skydive://pair?"))
        XCTAssertTrue(deepLink.contains("host=192.168.1.42"))
        XCTAssertTrue(deepLink.contains("port=8787"))
        XCTAssertTrue(deepLink.contains("ts=100.98.12.34"))
        XCTAssertTrue(deepLink.contains("token=sec123"))
        XCTAssertTrue(deepLink.contains("name=MacBook%20Air"))
    }

    func testRenderSetupHTMLIncludesApkAndDeepLink() {
        let htmlLocal = SetupPairingBuilder.renderSetupHTML(
            hostName: "Daisaku's MacBook",
            lanHost: "192.168.1.42",
            tailscaleHost: "100.98.12.34",
            wsPort: 8787,
            token: "tok",
            hasLocalApk: true
        )
        XCTAssertTrue(htmlLocal.contains("href=\"/app.apk\""))
        XCTAssertTrue(htmlLocal.contains("skydive://pair?"))
        XCTAssertTrue(htmlLocal.contains("100.98.12.34:8787"))
        XCTAssertTrue(htmlLocal.contains("Daisaku&#39;s MacBook"))

        let htmlRemote = SetupPairingBuilder.renderSetupHTML(
            hostName: "MacBook",
            lanHost: "192.168.1.42",
            tailscaleHost: nil,
            wsPort: 8787,
            token: nil,
            hasLocalApk: false
        )
        XCTAssertTrue(htmlRemote.contains("https://github.com/kamihicouki/skydive-remote/releases"))
    }
}
