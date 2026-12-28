#if DEBUG && STAGING_DIRECT_READER
/// Created by the trusted tap handler, before any asynchronous handoff.
/// A notification's payload, posting time and wall clock are never inputs.
struct ReaderReceipt: Sendable {
    // Include suspension even before the window and its lifecycle observers exist.
    let received = ContinuousClock.now
    var deadline: ContinuousClock.Instant { received.advanced(by: .seconds(10)) }

    func isLive(at now: ContinuousClock.Instant = .now) -> Bool {
        now >= received && now < deadline
    }

    func canPresentConsent(at now: ContinuousClock.Instant = .now) -> Bool {
        isLive(at: now) && now.advanced(by: .seconds(4)) <= deadline
    }
}

/// A closed operation has no retry authority. Only a matching foreground
/// viewer may see or hear the instructions.
struct ReaderNotice {
    private var pending = false

    mutating func record(_ notify: Bool) {
        // A late callback can retire an already spent consent.
        if notify { pending = true }
    }

    mutating func take() -> Bool {
        defer { pending = false }
        return pending
    }

    static func restoreFocus(keyWindow: Bool, foreground: Bool, unlocked: Bool) -> Bool {
        keyWindow && foreground && unlocked
    }

    static func allowed(released: Bool, sameViewer: Bool, foreground: Bool, cancelled: Bool) -> Bool {
        released && sameViewer && foreground && !cancelled
    }
}

/// Records eligibility for an informational expiry notice, never permission
/// to open the Wave. Either the timer or a late reply can finish first.
enum ReaderConsentState {
    case idle, preparing, prompting, accepted

    mutating func retire(expired: Bool, sameViewer: Bool) -> Bool {
        defer { self = .idle }
        return self != .idle && expired && sameViewer
    }
}
#endif
