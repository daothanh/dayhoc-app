import Foundation
import Testing
@testable import DayHoc

struct PushTests {
    @Test func payloadWithNotificationIdOpensInbox() {
        #expect(PushPayload.opensNotifications(["notificationId": "n1", "type": "x"]))
        #expect(!PushPayload.opensNotifications(["type": "x"]))
        #expect(!PushPayload.opensNotifications(["notificationId": ""]))
        #expect(!PushPayload.opensNotifications(["notificationId": 5]))
    }

    @Test func registrationDedupesSameTokenUntilReset() {
        var state = PushRegistrationState()
        // #expect không gọi được hàm mutating bên trong macro: gom kết quả ra trước.
        let first = state.claim(userId: "u1", token: "t1")
        let same = state.claim(userId: "u1", token: "t1")
        let newToken = state.claim(userId: "u1", token: "t2")
        let newUser = state.claim(userId: "u2", token: "t2")
        state.reset()
        let afterReset = state.claim(userId: "u2", token: "t2")
        #expect(first && !same && newToken && newUser && afterReset)
    }

    @MainActor @Test func tapIsConsumedOnceAndIgnoredWhenLoggedOut() {
        let push = PushController()
        push.isLoggedIn = { false }
        push.tapped(opensNotifications: true)
        #expect(!push.consumeOpenRequest())

        push.isLoggedIn = { true }
        push.tapped(opensNotifications: false)
        #expect(!push.consumeOpenRequest())
        push.tapped(opensNotifications: true)
        #expect(push.consumeOpenRequest())
        #expect(!push.consumeOpenRequest())
    }

    @MainActor @Test func coldStartTapBeforeHooksIsKept() {
        let push = PushController()
        push.tapped(opensNotifications: true)
        #expect(push.consumeOpenRequest())
    }

    @MainActor @Test func tokenTriggersHookOnlyWhenPresent() {
        let push = PushController()
        var calls = 0
        push.onToken = { calls += 1 }
        push.receive(token: "t")
        push.receive(token: nil)
        #expect(calls == 1)
        #expect(push.fcmToken == nil)
    }
}
