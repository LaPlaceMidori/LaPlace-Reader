import Foundation

/// Thread-safe sliding-window requests-per-minute (RPM) limiter implemented as a Swift `actor`.
/// Fixes Anx Reader's lockless `_throttleIfNeeded()` concurrency race condition.
public actor AIRateLimiter {
    private var requestTimestamps: [Date] = []
    private var maxRequestsPerMinute: Int
    private let windowSeconds: TimeInterval

    /// - Parameters:
    ///   - maxRequestsPerMinute: Maximum allowed requests per 60-second sliding window.
    ///     A value `<= 0` disables rate limiting.
    ///   - windowSeconds: Sliding window duration in seconds (default 60).
    public init(maxRequestsPerMinute: Int = 20, windowSeconds: TimeInterval = 60.0) {
        self.maxRequestsPerMinute = maxRequestsPerMinute
        self.windowSeconds = max(1.0, windowSeconds)
    }

    public func updateLimit(_ rpm: Int) {
        self.maxRequestsPerMinute = rpm
    }

    public func currentLimit() -> Int {
        maxRequestsPerMinute
    }

    public func recentRequestCount(now: Date = Date()) -> Int {
        pruneExpired(now: now)
        return requestTimestamps.count
    }

    /// Waits until a request slot is available inside the sliding window, then records the request.
    /// Respects Swift structured concurrency cancellation immediately while waiting.
    public func acquire() async throws {
        while true {
            try Task.checkCancellation()
            let limit = maxRequestsPerMinute
            if limit <= 0 {
                return
            }

            let now = Date()
            pruneExpired(now: now)

            if requestTimestamps.count < limit {
                requestTimestamps.append(now)
                return
            }

            guard let oldest = requestTimestamps.first else {
                requestTimestamps.append(now)
                return
            }

            let waitDuration = windowSeconds - now.timeIntervalSince(oldest) + 0.05
            if waitDuration <= 0 {
                pruneExpired(now: Date())
                continue
            }

            let nanos = UInt64(max(0.01, waitDuration) * 1_000_000_000)
            try await Task.sleep(nanoseconds: nanos)
        }
    }

    /// Non-blocking attempt to acquire a slot; returns `true` if acquired immediately, `false` if throttled.
    public func tryAcquire(now: Date = Date()) -> Bool {
        let limit = maxRequestsPerMinute
        if limit <= 0 {
            return true
        }
        pruneExpired(now: now)
        guard requestTimestamps.count < limit else {
            return false
        }
        requestTimestamps.append(now)
        return true
    }

    public func reset() {
        requestTimestamps.removeAll()
    }

    private func pruneExpired(now: Date) {
        let cutoff = now.addingTimeInterval(-windowSeconds)
        requestTimestamps.removeAll { $0 <= cutoff }
    }
}
