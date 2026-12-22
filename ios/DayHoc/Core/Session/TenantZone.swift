import SwiftUI

extension EnvironmentValues {
    /// Múi giờ tenant của vai trò đang mở (`tenantTimeZone`); RootView đặt, mặc định múi giờ máy.
    @Entry var tenantTimeZone: TimeZone = .autoupdatingCurrent
}

/// Ngày hôm nay theo `tz`, biểu diễn bằng nửa đêm múi giờ máy như mọi ngày khác của form (DatePicker, `parseIsoDate`).
func calendarToday(in tz: TimeZone, now: Date = .now) -> Date {
    var tenant = Calendar(identifier: .gregorian)
    tenant.timeZone = tz
    return Calendar(identifier: .gregorian).date(from: tenant.dateComponents([.year, .month, .day], from: now)) ?? now
}
