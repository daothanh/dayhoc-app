import Foundation
import os
import Testing
@testable import DayHoc

private let one = #"{"id":"g1","classId":"c1","name":"A","kind":"test","date":"2026-11-05","scale":10,"weight":1,"gradedCount":0}"#

/// Qua `APIClient` thật, máy chủ giả: đường dẫn, khóa, body và cách hiểu câu trả lời của lệnh ghi.
@MainActor
struct GradesWireTests {
    private let tokens = InMemoryTokenStore(Tokens(accessToken: "at", refreshToken: "rt"))

    private func api(_ server: MockServer) -> GradesAPI { GradesAPI(api: server.makeClient(tokenStore: tokens)) }

    private func failure(_ stub: Stub) async -> SendFailure? {
        let server = MockServer { _ in stub }
        do {
            _ = try await api(server).create(classId: "c1", key: "k", body: GradeItemBody(name: "A"))
            return nil
        } catch {
            return (error as? APIError).map(SendFailure.init)
        }
    }

    @Test func pathsKeysAndForce() async throws {
        let server = MockServer { r in
            switch r.httpMethod {
            case "GET": Stub(status: 200, json: #"{"items":[\#(one)]}"#)
            case "POST": Stub(status: 201, json: one)
            case "DELETE": .noContent
            default: Stub(status: 200, json: one)
            }
        }
        let api = api(server)
        #expect(try await api.list(classId: "c1").items.map(\.id) == ["g1"])
        _ = try await api.create(classId: "c1", key: "k1", body: GradeItemBody(name: "A"))
        _ = try await api.update("g1", key: "k2", body: GradeItemBody(weight: 2))
        try await api.delete("g1", key: "k3", force: false)
        try await api.delete("g1", key: "k4", force: true)
        #expect(server.requests.map { "\($0.httpMethod ?? "") \($0.url?.path ?? "") \($0.url?.query ?? "-") \($0.value(forHTTPHeaderField: "Idempotency-Key") ?? "-")" } == [
            "GET /v1/classes/c1/grade-items - -", "POST /v1/classes/c1/grade-items - k1", "PATCH /v1/grade-items/g1 - k2",
            "DELETE /v1/grade-items/g1 - k3", "DELETE /v1/grade-items/g1 force=true k4",
        ])
    }

    @Test func gradebookAndPutGrades() async throws {
        let server = MockServer { r in
            r.httpMethod == "GET"
                ? Stub(status: 200, json: #"{"item":\#(one),"rows":[{"studentId":"a","fullName":"An","status":"paused","editable":true,"score":8.5,"comment":null,"willNotify":true,"average":7.25}]}"#)
                : Stub(status: 200, json: #"{"rows":[],"parentsToNotify":2,"notifyAt":"2026-11-13T00:00:00.000Z"}"#)
        }
        let api = api(server)
        #expect(try await api.gradebook("g1").rows == [gradeRow("a", 8.5, status: "paused", willNotify: true, average: 7.25, name: "An")])
        let body = GradesBody(expectedScale: 10, cells: [.init(studentId: "a", score: .init(base: 8.5, value: nil))])
        #expect(try await api.putGrades("g1", key: "k", body: body) == PutGradesResultDTO(rows: [], parentsToNotify: 2, notifyAt: "2026-11-13T00:00:00.000Z"))
        #expect(server.requests.map { "\($0.httpMethod ?? "") \($0.url?.path ?? "") \($0.value(forHTTPHeaderField: "Idempotency-Key") ?? "-")" } == [
            "GET /v1/grade-items/g1/gradebook -", "PUT /v1/grade-items/g1/grades k",
        ])
    }

    @Test func expiredTokenRefreshesOnceAndKeepsKey() async throws {
        let server = MockServer { r in
            if r.url?.path == "/v1/auth/refresh" { return Stub(status: 200, json: #"{"access_token":"at2","refresh_token":"rt2"}"#) }
            return r.value(forHTTPHeaderField: "Authorization") == "Bearer at2" ? Stub(status: 201, json: one) : .error(401, "TOKEN_EXPIRED")
        }
        _ = try await api(server).create(classId: "c1", key: "k", body: GradeItemBody(name: "A"))
        #expect(server.requests(to: "classes/c1/grade-items").map { $0.value(forHTTPHeaderField: "Idempotency-Key") } == ["k", "k"])
    }

    @Test func redirectIsNotFollowedAndIsUnknown() async {
        let server = MockServer { _ in Stub(status: 302, location: "/v1/khac") }
        let error = await #expect(throws: APIError.self) { _ = try await api(server).create(classId: "c1", key: "k", body: GradeItemBody(name: "A")) }
        #expect(error.map(SendFailure.init)?.maybeApplied == true)
        #expect(server.requests.count == 1)
    }

    /// Hủy khi lệnh đã rời máy: máy chủ có thể đã nhận.
    @Test func cancelledTaskIsUnknown() async {
        let answer = DispatchSemaphore(value: 0)
        let server = MockServer { _ in
            answer.wait()
            return Stub(status: 201, json: one)
        }
        let api = api(server)
        let sending = Task { try await api.create(classId: "c1", key: "k", body: GradeItemBody(name: "A")) }
        await eventually { server.requests.count == 1 }
        sending.cancel()
        let error = await #expect(throws: APIError.self) { _ = try await sending.value }
        #expect(error.map(SendFailure.init)?.maybeApplied == true)
        answer.signal()
    }

    /// Trang chặn mạng trả 200, hay 201 không đọc được, không phải là đã lưu cũng không phải là chưa lưu.
    @Test func oddSuccessIsUnknownAndRefusalIsNot() async {
        #expect(await failure(Stub(status: 200, json: one))?.maybeApplied == true)
        #expect(await failure(Stub(status: 201, json: "<html>"))?.maybeApplied == true)
        #expect(await failure(.error(503, "SERVICE_UNAVAILABLE"))?.maybeApplied == true)
        #expect(await failure(.error(422, "VALIDATION_FAILED"))?.maybeApplied == false)
        #expect(await failure(.error(402, "READONLY_PLAN_LIMIT"))?.maybeApplied == false)
    }
}
