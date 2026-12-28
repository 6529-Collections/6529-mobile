@main
enum ReaderConsentTests {
    static func main() {
        for phase in [ReaderConsentState.idle, .preparing, .prompting, .accepted] {
            for expired in [false, true] {
                for unchanged in [false, true] {
                    var consent = phase
                    let expected = phase != .idle && expired && unchanged
                    let notified = consent.retire(expired: expired, sameViewer: unchanged)
                    precondition(notified == expected)
                    precondition(!consent.retire(expired: true, sameViewer: true))
                }
            }
        }
        print("Passed 16 consent expiry and repeat callback cases")

        for bits in 0..<16 {
            let allowed = ReaderNotice.allowed(
                released: (bits & 1) != 0, sameViewer: (bits & 2) != 0,
                foreground: (bits & 4) != 0, cancelled: (bits & 8) != 0
            )
            precondition(allowed == (bits == 7))
        }
        print("Passed 16 foreground expiry notice cases")

        for bits in 0..<8 {
            let restore = ReaderNotice.restoreFocus(
                keyWindow: (bits & 1) != 0, foreground: (bits & 2) != 0, unlocked: (bits & 4) != 0
            )
            precondition(restore == (bits == 7))
        }
        print("Passed 8 focus restoration cases")

        let receipt = ReaderReceipt()
        let start = receipt.received
        let handedOff = receipt
        precondition(!receipt.isLive(at: start.advanced(by: .milliseconds(-1))))
        precondition(receipt.isLive(at: start))
        precondition(handedOff.deadline == start.advanced(by: .seconds(10)))
        precondition(handedOff.isLive(at: start.advanced(by: .milliseconds(9_999))))
        precondition(!handedOff.isLive(at: receipt.deadline))
        precondition(!handedOff.isLive(at: start.advanced(by: .milliseconds(10_001))))
        print("Passed 6 original tap deadline cases")
        precondition(receipt.canPresentConsent(at: start))
        precondition(receipt.canPresentConsent(at: start.advanced(by: .seconds(6))))
        precondition(!receipt.canPresentConsent(at: start.advanced(by: .milliseconds(6_001))))
        precondition(!receipt.canPresentConsent(at: receipt.deadline))

        for phase in [ReaderConsentState.preparing, .prompting, .accepted] {
            var notice = ReaderNotice()
            var state = phase
            notice.record(state.retire(expired: true, sameViewer: true))
            notice.record(state.retire(expired: true, sameViewer: true))
            precondition(notice.take())
            precondition(!notice.take())
        }
        print("Passed 4 prompt boundaries and 3 repeated retirement sequences")
    }
}
