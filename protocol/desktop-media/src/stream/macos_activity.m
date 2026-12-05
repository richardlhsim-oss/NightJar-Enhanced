// macOS App Nap and timer-coalescing inhibition during active streams (nightjar#274).
// Compiled with `-fobjc-arc -Wall -Werror -mmacosx-version-min=13.0`.

#import <Foundation/Foundation.h>

void *nj_begin_latency_activity(void) {
    @autoreleasepool {
        NSActivityOptions options =
            NSActivityUserInitiated | NSActivityLatencyCritical;
        id<NSObject> token = [[NSProcessInfo processInfo]
            beginActivityWithOptions:options
                              reason:@"Low-latency game and audio streaming"];
        if (!token) {
            return NULL;
        }
        return (__bridge_retained void *)token;
    }
}

void nj_end_latency_activity(void *token_ptr) {
    if (!token_ptr) {
        return;
    }
    @autoreleasepool {
        id<NSObject> token = (__bridge_transfer id<NSObject>)token_ptr;
        [[NSProcessInfo processInfo] endActivity:token];
    }
}
