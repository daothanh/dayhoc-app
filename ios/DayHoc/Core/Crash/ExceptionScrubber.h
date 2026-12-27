#import <Foundation/Foundation.h>

NS_ASSUME_NONNULL_BEGIN

/// Bản thay thế giữ tên lỗi và vị trí trong mã, bỏ `reason` và `userInfo`.
FOUNDATION_EXPORT NSException *DHExceptionWithoutReason(NSException *exception);

/// Chạy `configure` (cài Crashlytics) rồi đặt bộ lọc trước handler mà Crashlytics cài ở luồng nền.
FOUNDATION_EXPORT void DHScrubExceptionsAfter(void (NS_NOESCAPE ^configure)(void));

NS_ASSUME_NONNULL_END
