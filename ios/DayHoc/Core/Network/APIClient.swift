import Foundation

/// Client API duy nhất của app (spec Mục 3.5): gắn Bearer, `x-request-id`, `x-client-info`;
/// gặp 401 thì làm mới token một luồng rồi gửi lại; refresh bị từ chối → xóa token, báo hết phiên.
final class APIClient: Sendable {
    /// Phát mỗi khi phiên hết hạn; app nghe để về màn đăng nhập.
    let sessionExpired: AsyncStream<Void>
    private let expiredContinuation: AsyncStream<Void>.Continuation
    private let baseURL: URL
    private let session: URLSession
    private let tokenStore: any TokenStore
    private let clientInfo: String
    private let refresher = TokenRefresher()

    /// - Parameter clientInfo: `teachhub-app/<version> (ios)`.
    init(baseURL: URL, session: URLSession, tokenStore: any TokenStore, clientInfo: String) {
        self.baseURL = baseURL
        self.session = session
        self.tokenStore = tokenStore
        self.clientInfo = clientInfo
        (sessionExpired, expiredContinuation) = AsyncStream.makeStream(of: Void.self)
    }

    /// Gọi API và giải mã JSON trả về.
    /// - Parameter authorized: `false` cho endpoint công khai (`/auth/otp/send`, `/auth/login`,
    ///   `/auth/refresh`): không gắn Bearer, 401 không kích hoạt làm mới.
    /// - Parameter headers: header riêng của lệnh, vd `Idempotency-Key`.
    func request<Response: Decodable>(
        _ method: String,
        _ path: String,
        query: [URLQueryItem] = [],
        body: (any Encodable & Sendable)? = nil,
        headers: [String: String] = [:],
        authorized: Bool = true
    ) async throws -> Response {
        let data = try await perform(method, path, query: query, body: body, headers: headers, authorized: authorized)
        do {
            return try JSONDecoder().decode(Response.self, from: data)
        } catch {
            throw APIError(kind: .invalidResponse)
        }
    }

    /// Gọi API không cần đọc body (204).
    func send(
        _ method: String,
        _ path: String,
        body: (any Encodable & Sendable)? = nil,
        headers: [String: String] = [:],
        authorized: Bool = true
    ) async throws {
        _ = try await perform(method, path, query: [], body: body, headers: headers, authorized: authorized)
    }

    /// PUT tệp lên URL presigned của kho S3 (ngoài `baseURL`). Không gắn Bearer hay header của app: URL đã ký,
    /// header lạ làm kho từ chối chữ ký. Trả mã HTTP; mất mạng → `APIError`.
    func putBlob(url: URL, headers: [String: String], data: Data) async throws -> Int {
        var request = URLRequest(url: url)
        request.httpMethod = "PUT"
        for (name, value) in headers { request.setValue(value, forHTTPHeaderField: name) }
        do {
            let (_, response) = try await session.upload(for: request, from: data)
            guard let http = response as? HTTPURLResponse else { throw APIError(kind: .invalidResponse) }
            return http.statusCode
        } catch let error as URLError {
            if error.code == .cancelled { throw CancellationError() }
            throw APIError(error)
        }
    }

    /// GET tệp từ URL presigned của kho S3. Như `putBlob`: không gắn Bearer hay header của app. Kho trả lỗi → `StorageRejected`.
    func getBlob(url: URL, maxBytes: Int) async throws -> Data {
        do {
            let (bytes, response) = try await session.bytes(for: URLRequest(url: url))
            guard let http = response as? HTTPURLResponse else { throw APIError(kind: .invalidResponse) }
            guard http.statusCode == 200 else { throw StorageRejected(status: http.statusCode) }
            var data = Data()
            // Đếm byte thật, không tin Content-Length.
            for try await byte in bytes {
                if data.count == maxBytes { throw FileTooLarge() }
                data.append(byte)
            }
            return data
        } catch let error as URLError {
            if error.code == .cancelled { throw CancellationError() }
            throw APIError(error)
        }
    }

    private func perform(
        _ method: String,
        _ path: String,
        query: [URLQueryItem],
        body: (any Encodable & Sendable)?,
        headers: [String: String],
        authorized: Bool
    ) async throws -> Data {
        let payload = try body.map { try JSONEncoder().encode($0) }
        var url = baseURL.appending(path: path)
        if !query.isEmpty { url.append(queryItems: query) }
        guard authorized else {
            return try check(await load(method, url, payload, headers, token: nil))
        }
        let token = tokenStore.load()?.accessToken
        var result = try await load(method, url, payload, headers, token: token)
        if result.response.statusCode == 401 {
            let fresh = try await refreshedToken(replacing: token)
            result = try await load(method, url, payload, headers, token: fresh)
            // Token vừa làm mới vẫn bị từ chối: phiên không dùng được nữa.
            if result.response.statusCode == 401 { expire() }
        }
        return try check(result)
    }

    private func load(
        _ method: String,
        _ url: URL,
        _ body: Data?,
        _ headers: [String: String],
        token: String?,
        delegate: (any URLSessionTaskDelegate)? = nil
    ) async throws -> (data: Data, response: HTTPURLResponse) {
        var request = URLRequest(url: url)
        for (name, value) in headers { request.setValue(value, forHTTPHeaderField: name) }
        request.httpMethod = method
        request.httpBody = body
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if body != nil { request.setValue("application/json", forHTTPHeaderField: "Content-Type") }
        request.setValue(UUID().uuidString.lowercased(), forHTTPHeaderField: "x-request-id")
        request.setValue(clientInfo, forHTTPHeaderField: "x-client-info")
        if let token { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        do {
            let (data, response) = try await session.data(for: request, delegate: delegate)
            guard let http = response as? HTTPURLResponse else { throw APIError(kind: .invalidResponse) }
            return (data, http)
        } catch let error as URLError {
            if error.code == .cancelled { throw CancellationError() }
            throw APIError(error)
        }
    }

    /// Gửi đúng một lần một lệnh kèm mã xác nhận: không tự làm mới phiên (401 `OTP_INVALID` gửi lại là mất thêm một lượt
    /// nhập), không gửi lại, không theo chuyển hướng. `nil` = server trả đúng mã `expected`; 2xx khác hay chuyển hướng
    /// không phải câu trả lời của API nên coi là chưa rõ. Chỉ ném `CancellationError`.
    /// Cùng luật với `sendOnce` trong `ManualSend.kt` bên Android.
    func sendOnce(
        _ method: String, _ path: String, body: any Encodable & Sendable, headers: [String: String], token: String, expected: Int
    ) async throws -> SendFailure? {
        do {
            let payload = try JSONEncoder().encode(body)
            let result = try await load(method, baseURL.appending(path: path), payload, headers, token: token, delegate: NoRedirect())
            let status = result.response.statusCode
            if status == expected { return nil }
            if (200..<400).contains(status) { return SendFailure(APIError(kind: .invalidResponse)) }
            _ = try check(result)
            return nil
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            // Lỗi lạ sau khi có thể đã gửi: coi như mất phản hồi.
            return SendFailure(error as? APIError ?? APIError(kind: .invalidResponse))
        }
    }

    /// Gửi lệnh ghi tiền hoặc nhận lời mời (lệnh phải biết chắc đã gửi hay chưa): đúng chuỗi `payload` đã lưu, không theo chuyển hướng, không tự gửi lại khi mất phản hồi. Chỉ 401 (bị chặn
    /// trước khi tới lệnh) mới làm mới phiên rồi gửi tiếp cùng khóa, cùng nội dung; không làm mới được thì ném chính 401 đó.
    /// Chỉ ném `APIError`: hủy giữa chừng hay lỗi lạ có thể đã gửi rồi nên cũng là mất phản hồi, 2xx không giải mã được cũng vậy.
    func postMoney<Response: Decodable>(_ path: String, payload: Data, key: String) async throws -> Response {
        do {
            return try JSONDecoder().decode(Response.self, from: check(await loadOnce("POST", baseURL.appending(path: path), payload, key: key)))
        } catch {
            throw error as? APIError ?? APIError(kind: .invalidResponse)
        }
    }

    /// Lệnh ghi phải biết chắc đã gửi hay chưa, cùng luật gửi và lỗi với `postMoney`. Chỉ mã `expected` là xong: 2xx khác hay chuyển hướng
    /// không phải câu trả lời của API nên là chưa rõ (`SendFailure.maybeApplied`).
    func sendWrite(
        _ method: String, _ path: String, query: [URLQueryItem] = [], payload: Data?, key: String, expected: Int
    ) async throws -> Data {
        var url = baseURL.appending(path: path)
        if !query.isEmpty { url.append(queryItems: query) }
        do {
            let result = try await loadOnce(method, url, payload, key: key)
            let status = result.response.statusCode
            if status != expected, (200..<400).contains(status) { throw APIError(kind: .invalidResponse) }
            return try check(result)
        } catch {
            throw error as? APIError ?? APIError(kind: .invalidResponse)
        }
    }

    /// Không theo chuyển hướng, không gửi lại khi mất phản hồi; chỉ 401 mới làm mới phiên rồi gửi tiếp.
    private func loadOnce(_ method: String, _ url: URL, _ payload: Data?, key: String) async throws -> (data: Data, response: HTTPURLResponse) {
        let headers = ["Idempotency-Key": key]
        let token = tokenStore.load()?.accessToken
        let result = try await load(method, url, payload, headers, token: token, delegate: NoRedirect())
        guard result.response.statusCode == 401, let fresh = try? await refreshedToken(replacing: token) else { return result }
        let again = try await load(method, url, payload, headers, token: fresh, delegate: NoRedirect())
        if again.response.statusCode == 401 { expire() }
        return again
    }

    private func check(_ result: (data: Data, response: HTTPURLResponse)) throws -> Data {
        let status = result.response.statusCode
        guard (200..<300).contains(status) else {
            throw APIError(
                status: status,
                body: result.data,
                retryAfterHeader: result.response.value(forHTTPHeaderField: "Retry-After")
            )
        }
        return result.data
    }

    /// Access token mới thay cho `failed`. Chạy trong `TokenRefresher` nên các request 401
    /// cùng lúc chỉ gọi `/auth/refresh` một lần.
    /// Nơi gửi bằng `sendOnce` tự gọi khi server báo `TOKEN_EXPIRED`.
    func refreshedToken(replacing failed: String?) async throws -> String {
        try await refresher.run { [self] in
            guard let tokens = tokenStore.load() else { throw expire() }
            // Request khác đã làm mới xong trong lúc request này chờ: dùng luôn token đó.
            if tokens.accessToken != failed { return tokens.accessToken }
            let fresh: RefreshResponse
            do {
                fresh = try await request(
                    "POST", "auth/refresh",
                    body: RefreshRequest(refreshToken: tokens.refreshToken),
                    authorized: false
                )
            } catch let error as APIError where error.status == 401 || error.status == 403 {
                // Refresh token hết hạn hoặc bị thu hồi. Chỉ xóa nếu phiên chưa đổi trong lúc chờ.
                guard tokenStore.load()?.refreshToken == tokens.refreshToken else { throw error }
                throw expire()
            }
            // Đăng xuất hoặc đăng nhập mới trong lúc chờ: bỏ kết quả, không làm phiên cũ sống lại.
            guard tokenStore.load()?.refreshToken == tokens.refreshToken else {
                throw APIError(kind: .http, status: 401, code: "UNAUTHENTICATED")
            }
            // Lưu lỗi thì request này vẫn dùng token mới; lần mở app sau có thể phải đăng nhập lại.
            try? tokenStore.save(Tokens(accessToken: fresh.accessToken, refreshToken: fresh.refreshToken))
            return fresh.accessToken
        }
    }

    /// Xóa token và báo hết phiên; trả lỗi để nơi gọi ném tiếp.
    @discardableResult
    private func expire() -> APIError {
        tokenStore.clear()
        expiredContinuation.yield()
        return APIError(kind: .http, status: 401, code: "UNAUTHENTICATED")
    }
}

struct SendFailure: Equatable {
    let error: APIError
    /// Phản hồi bị mất hoặc không rõ, server có thể đã làm xong lệnh.
    let maybeApplied: Bool

    init(_ error: APIError) {
        self.error = error
        // 401 và 429 bị chặn trước khi tới lệnh.
        maybeApplied = error.retryable && !error.neverLeftDevice && error.status != 401 && error.status != 429
    }
}

private final class NoRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest
    ) async -> URLRequest? { nil }
}
