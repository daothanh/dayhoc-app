import Testing
@testable import DayHoc

/// Android không có ca unit riêng cho `UnsavedChanges` (kiểm qua `InviteLinkFlowTest`); iOS tự giữ danh sách nên cần ca này.
@MainActor
struct UnsavedChangesTests {
    @Test func asksWithTheLastUnsavedScreenAndWaitsForAnySaving() {
        final class Screen {}
        let (below, above) = (Screen(), Screen())
        let changes = UnsavedChanges()
        #expect(changes.prompt == nil && !changes.saving)
        changes.set(.init(unsaved: true, saving: false, prompt: .attendance), for: ObjectIdentifier(below))
        changes.set(.init(unsaved: false, saving: true, prompt: .form), for: ObjectIdentifier(above))
        #expect(changes.prompt == .attendance && changes.saving)
        changes.set(.init(unsaved: true, saving: false, prompt: .sent), for: ObjectIdentifier(above))
        #expect(changes.prompt == .sent && !changes.saving)
        changes.remove(ObjectIdentifier(above))
        #expect(changes.prompt == .attendance)
        changes.remove(ObjectIdentifier(below))
        #expect(changes.prompt == nil)
    }
}
