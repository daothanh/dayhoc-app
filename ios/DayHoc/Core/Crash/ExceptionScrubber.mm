#import "ExceptionScrubber.h"
#import <cxxabi.h>
#import <exception>
#import <unistd.h>

@interface DHScrubbedException : NSException
@property (nonatomic, copy) NSArray<NSNumber *> *addresses;
@end

@implementation DHScrubbedException
// Ném lại sẽ ghi vị trí mới: luôn trả vị trí của lỗi gốc.
- (NSArray<NSNumber *> *)callStackReturnAddresses { return self.addresses; }
@end

NSException *DHExceptionWithoutReason(NSException *exception) {
    DHScrubbedException *scrubbed = [[DHScrubbedException alloc] initWithName:exception.name reason:nil userInfo:nil];
    scrubbed.addresses = exception.callStackReturnAddresses;
    return scrubbed;
}

static std::terminate_handler next;

/// Crashlytics đọc lỗi đang ném bằng `throw;`, nên ném bản đã lọc rồi mới gọi handler của nó.
static void scrubAndForward() {
    if (abi::__cxa_current_exception_type()) {
        try {
            @try {
                throw;
            } @catch (NSException *exception) {
                @try {
                    @throw DHExceptionWithoutReason(exception);
                } @catch (NSException *) {
                    next();
                }
            }
        } catch (...) {
            // Lỗi C++: gọi ngay trong catch, ra ngoài thì handler không còn thấy lỗi.
            next();
        }
    }
    next();
    abort();
}

void DHScrubExceptionsAfter(void (NS_NOESCAPE ^configure)(void)) {
    std::terminate_handler before = std::get_terminate();
    configure();
    dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INITIATED, 0), ^{
        // Crashlytics không báo khi cài xong; gắn debugger thì không cài, nên chỉ đợi tối đa 5 giây.
        for (int i = 0; i < 1000; i++) {
            if (std::get_terminate() != before) {
                next = std::get_terminate();
                std::set_terminate(scrubAndForward);
                return;
            }
            usleep(5000);
        }
    });
}
