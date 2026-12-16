import Foundation

/// Quality tier specification controlling capture resolution, frame rate, JPEG quality, and H.264 target bitrate.
public struct AdaptiveQualityTier: Equatable, Sendable {
    public let name: String
    public let maxWidth: Int
    public let fps: Int
    public let jpegQuality: Double
    public let h264BitrateBps: Int

    public init(
        name: String,
        maxWidth: Int,
        fps: Int,
        jpegQuality: Double,
        h264BitrateBps: Int
    ) {
        self.name = name
        self.maxWidth = maxWidth
        self.fps = fps
        self.jpegQuality = jpegQuality
        self.h264BitrateBps = h264BitrateBps
    }

    /// Tier 0: Low-latency Wi-Fi / local hotspot (`< 45 ms` sustained RTT).
    public static let ultraLan = AdaptiveQualityTier(
        name: "ultra_lan",
        maxWidth: 1440,
        fps: 24,
        jpegQuality: 0.72,
        h264BitrateBps: 2_800_000
    )

    /// Tier 1: Standard LAN / strong 5G (`< 85 ms` sustained RTT).
    public static let lan = AdaptiveQualityTier(
        name: "lan",
        maxWidth: 1280,
        fps: 20,
        jpegQuality: 0.65,
        h264BitrateBps: 2_000_000
    )

    /// Tier 2: Mobile / LTE (`< 105 ms` sustained RTT, or stepped down on moderate congestion).
    public static let mobile = AdaptiveQualityTier(
        name: "mobile",
        maxWidth: 960,
        fps: 14,
        jpegQuality: 0.52,
        h264BitrateBps: 1_100_000
    )

    /// Tier 3: Severe congestion / weak cellular fallback (`RTT > 240 ms` or repeated drops).
    public static let saver = AdaptiveQualityTier(
        name: "saver",
        maxWidth: 720,
        fps: 8,
        jpegQuality: 0.42,
        h264BitrateBps: 600_000
    )

    public static let allTiers: [AdaptiveQualityTier] = [
        .ultraLan,
        .lan,
        .mobile,
        .saver
    ]
}

/// Stateful adaptive bitrate/resolution controller driven by WebSocket RTT samples and outbound backpressure drops.
///
/// Degrades quickly on link congestion (`RTT > 120 ms` or `>= 3` drops in window; emergency jump to Tier 3 on `RTT > 240 ms`)
/// and upgrades conservatively one tier at a time after `>= 6.0 s` of zero-drop sustained low RTT with a `3.0 s` step cooldown.
public final class AdaptiveStreamController {
    private struct RttSample {
        let ms: Int
        let timestamp: TimeInterval
    }

    public let tiers: [AdaptiveQualityTier]
    public let minStepInterval: TimeInterval
    public let cleanUpgradeWindow: TimeInterval
    public let dropWindow: TimeInterval
    public let rttWindowSize: Int

    public let severeCongestionRttMs: Int = 240
    public let moderateCongestionRttMs: Int = 120
    public let dropDegradeThreshold: Int = 3
    public let tier0UpgradeMaxRttMs: Double = 45.0
    public let tier1UpgradeMaxRttMs: Double = 85.0
    public let tier2UpgradeMaxRttMs: Double = 105.0

    private let defaultInitialTierIndex: Int
    public private(set) var currentTierIndex: Int
    public var currentTier: AdaptiveQualityTier { tiers[currentTierIndex] }

    public var onTierChanged: ((AdaptiveQualityTier) -> Void)?

    private var rttSamples: [RttSample] = []
    private var dropTimestamps: [TimeInterval] = []
    private var lastStepAt: TimeInterval?
    private var cleanSince: TimeInterval?
    private var lastCongestionAt: TimeInterval?

    public init(
        tiers: [AdaptiveQualityTier] = AdaptiveQualityTier.allTiers,
        initialTierIndex: Int = 1,
        minStepInterval: TimeInterval = 3.0,
        cleanUpgradeWindow: TimeInterval = 6.0,
        dropWindow: TimeInterval = 3.0,
        rttWindowSize: Int = 5
    ) {
        let validTiers = tiers.isEmpty ? AdaptiveQualityTier.allTiers : tiers
        self.tiers = validTiers
        let clampedInitial = min(max(initialTierIndex, 0), validTiers.count - 1)
        self.defaultInitialTierIndex = clampedInitial
        self.currentTierIndex = clampedInitial
        self.minStepInterval = max(0.0, minStepInterval)
        self.cleanUpgradeWindow = max(0.5, cleanUpgradeWindow)
        self.dropWindow = max(0.5, dropWindow)
        self.rttWindowSize = max(2, rttWindowSize)
    }

    public func reset(initialTierIndex: Int? = nil) {
        let target = initialTierIndex ?? defaultInitialTierIndex
        currentTierIndex = min(max(target, 0), tiers.count - 1)
        rttSamples.removeAll()
        dropTimestamps.removeAll()
        lastStepAt = nil
        cleanSince = nil
        lastCongestionAt = nil
    }

    /// Manually pins/sets the active tier index (for example when the user selects a preset) and resets cooldown timers.
    public func setTierIndex(_ index: Int, at timestamp: TimeInterval? = nil) {
        let clamped = min(max(index, 0), tiers.count - 1)
        let changed = clamped != currentTierIndex
        currentTierIndex = clamped
        if let ts = timestamp {
            lastStepAt = ts
            if cleanSince == nil {
                cleanSince = ts
            }
        }
        if changed {
            onTierChanged?(currentTier)
        }
    }

    /// Records a positive frame delivery timestamp to anchor clean-delivery intervals even before the first ping reply.
    @discardableResult
    public func recordCleanDelivery(at timestamp: TimeInterval) -> AdaptiveQualityTier {
        if cleanSince == nil {
            cleanSince = timestamp
        }
        pruneOldEvents(at: timestamp)
        return evaluateUpgradeIfEligible(at: timestamp)
    }

    /// Records a round-trip latency sample in milliseconds and updates the active quality tier.
    @discardableResult
    public func recordRtt(ms: Int, at timestamp: TimeInterval) -> AdaptiveQualityTier {
        let clampedMs = max(1, ms)
        if cleanSince == nil {
            cleanSince = timestamp
        }

        rttSamples.append(RttSample(ms: clampedMs, timestamp: timestamp))
        if rttSamples.count > rttWindowSize * 2 {
            rttSamples.removeFirst(rttSamples.count - rttWindowSize * 2)
        }
        pruneOldEvents(at: timestamp)

        let saverIndex = tiers.count - 1

        // Emergency cliff: RTT > 240 ms jumps immediately to lowest tier ("saver")
        if clampedMs > severeCongestionRttMs {
            cleanSince = timestamp
            lastCongestionAt = timestamp
            if currentTierIndex < saverIndex {
                applyTierChange(to: saverIndex, at: timestamp)
            }
            return currentTier
        }

        // Moderate congestion: RTT > 120 ms degrades by one tier respecting step cooldown
        let postStepMeanRtt = rollingMeanRtt(since: lastCongestionAt, minSampleCount: 2)
        if clampedMs > moderateCongestionRttMs || (postStepMeanRtt ?? 0.0) > Double(moderateCongestionRttMs) {
            cleanSince = timestamp
            lastCongestionAt = timestamp
            if currentTierIndex < saverIndex && canStep(at: timestamp) {
                applyTierChange(to: currentTierIndex + 1, at: timestamp)
            }
            return currentTier
        }

        return evaluateUpgradeIfEligible(at: timestamp)
    }

    /// Records an outbound frame drop caused by WebSocket / encoder backpressure and degrades tier if threshold reached.
    @discardableResult
    public func recordBackpressureDrop(at timestamp: TimeInterval) -> AdaptiveQualityTier {
        dropTimestamps.append(timestamp)
        cleanSince = timestamp
        lastCongestionAt = timestamp
        pruneOldEvents(at: timestamp)

        let saverIndex = tiers.count - 1
        if dropTimestamps.count >= dropDegradeThreshold && currentTierIndex < saverIndex && canStep(at: timestamp) {
            dropTimestamps.removeAll()
            applyTierChange(to: currentTierIndex + 1, at: timestamp)
        }
        return currentTier
    }

    /// Re-evaluates upgrade eligibility at `timestamp`.
    @discardableResult
    public func evaluate(at timestamp: TimeInterval) -> AdaptiveQualityTier {
        if cleanSince == nil {
            cleanSince = timestamp
        }
        pruneOldEvents(at: timestamp)
        return evaluateUpgradeIfEligible(at: timestamp)
    }

    // MARK: - Internal Evaluation

    private func evaluateUpgradeIfEligible(at timestamp: TimeInterval) -> AdaptiveQualityTier {
        guard currentTierIndex > 0,
              canStep(at: timestamp),
              dropTimestamps.isEmpty,
              let cleanStart = cleanSince,
              (timestamp - cleanStart) >= cleanUpgradeWindow else {
            return currentTier
        }

        guard let cleanMeanRtt = rollingMeanRtt(since: lastCongestionAt, minSampleCount: 2) else {
            return currentTier
        }

        let targetCeilingIndex: Int
        if cleanMeanRtt < tier0UpgradeMaxRttMs {
            targetCeilingIndex = 0
        } else if cleanMeanRtt < tier1UpgradeMaxRttMs {
            targetCeilingIndex = min(1, tiers.count - 1)
        } else if cleanMeanRtt < tier2UpgradeMaxRttMs {
            targetCeilingIndex = min(2, tiers.count - 1)
        } else {
            return currentTier
        }

        if currentTierIndex > targetCeilingIndex {
            // Upgrade conservatively one step at a time
            applyTierChange(to: currentTierIndex - 1, at: timestamp)
        }

        return currentTier
    }

    private func canStep(at timestamp: TimeInterval) -> Bool {
        guard let last = lastStepAt else { return true }
        return (timestamp - last) >= minStepInterval
    }

    private func applyTierChange(to newIndex: Int, at timestamp: TimeInterval) {
        let clamped = min(max(newIndex, 0), tiers.count - 1)
        guard clamped != currentTierIndex else { return }
        currentTierIndex = clamped
        lastStepAt = timestamp
        onTierChanged?(currentTier)
    }

    private func rollingMeanRtt(since cutoffExclusive: TimeInterval?, minSampleCount: Int = 1) -> Double? {
        let filtered: ArraySlice<RttSample>
        if let cutoff = cutoffExclusive {
            let cleanOnly = rttSamples.filter { $0.timestamp > cutoff }
            filtered = cleanOnly.suffix(rttWindowSize)
        } else {
            filtered = rttSamples.suffix(rttWindowSize)
        }
        guard filtered.count >= minSampleCount else { return nil }
        let total = filtered.reduce(0) { $0 + $1.ms }
        return Double(total) / Double(filtered.count)
    }

    private func pruneOldEvents(at timestamp: TimeInterval) {
        let dropCutoff = timestamp - dropWindow
        dropTimestamps.removeAll { $0 < dropCutoff }

        let rttCutoff = timestamp - max(cleanUpgradeWindow * 2.0, 12.0)
        rttSamples.removeAll { $0.timestamp < rttCutoff }
    }
}
