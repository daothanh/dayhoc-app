/// Kết quả của `task`, chờ tối đa `wait` rồi ném `APIError` hết giờ; `task` vẫn chạy tiếp. Nơi gọi bị hủy thì ném `CancellationError`.
func value<T: Sendable>(of task: Task<T, any Error>, within wait: Duration) async throws -> T {
    let (results, continuation) = AsyncThrowingStream.makeStream(of: T.self)
    let timer = Task {
        try await Task.sleep(for: wait)
        continuation.finish(throwing: APIError(kind: .timeout))
    }
    defer { timer.cancel() }
    Task {
        do { continuation.yield(try await task.value) } catch { continuation.finish(throwing: error) }
    }
    for try await result in results { return result }
    throw CancellationError()
}
