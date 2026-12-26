import Foundation
import ImageIO
import os
import Testing
import UniformTypeIdentifiers
@testable import DayHoc

/// Biên lai: xin URL qua API rồi tải thẳng từ "kho S3" (cùng máy chủ giả, khác đường dẫn). Cùng ca với `SignedImagesTest` bên Android.
struct SignedImagesTests {
    /// `stored`: phản hồi của kho theo lần tải, hết thì lặp lại phần tử cuối.
    private func images(_ stored: [Stub], ask: Stub? = nil) -> (MockServer, SignedImages) {
        let gets = OSAllocatedUnfairLock(initialState: 0)
        let server = MockServer { request in
            if request.url?.path.hasPrefix("/s3/") == true {
                return stored[min(gets.withLock { n in defer { n += 1 }; return n }, stored.count - 1)]
            }
            return ask ?? Stub(json: #"{"url":"https://\#(request.url!.host()!)/s3/1?X-Amz-Signature=x","expiresAt":"2026-12-07T09:10:00+07:00"}"#)
        }
        return (server, SignedImages(api: server.makeClient(tokenStore: InMemoryTokenStore(Tokens(accessToken: "at", refreshToken: "rt")))))
    }

    @Test func downloadsWithoutSendingTokenToStorage() async throws {
        let (server, images) = images([Stub(json: "abc")])
        #expect(try await images.download(fileId: "f1") == Data("abc".utf8))
        #expect(server.requests.map { $0.url?.path } == ["/v1/files/f1/download-url", "/s3/1"])
        #expect(server.requests.map { $0.value(forHTTPHeaderField: "Authorization") } == ["Bearer at", nil])
    }

    @Test func expiredUrlIsAskedAgainOnce() async throws {
        let (server, images) = images([Stub(status: 403), Stub(json: "ok")])
        #expect(try await images.download(fileId: "f1") == Data("ok".utf8))
        #expect(server.requests.count == 4)

        let (server2, always) = self.images([Stub(status: 403)])
        await #expect(throws: StorageRejected(status: 403)) { try await always.download(fileId: "f1") }
        #expect(server2.requests.count == 4)
    }

    @Test func otherFailuresAreNotAskedAgain() async throws {
        let (server, missing) = images([Stub(status: 404)])
        await #expect(throws: StorageRejected(status: 404)) { try await missing.download(fileId: "f1") }
        #expect(server.requests.count == 2)

        let (server2, refused) = images([Stub(json: "x")], ask: .error(404, "NOT_FOUND"))
        do {
            _ = try await refused.download(fileId: "f1")
            Issue.record("phải lỗi")
        } catch { #expect((error as? APIError)?.code == "NOT_FOUND") }
        #expect(server2.requests.count == 1)

        let (server3, dropped) = images([Stub(failure: URLError(.networkConnectionLost))])
        await #expect(throws: (any Error).self) { try await dropped.download(fileId: "f1") }
        #expect(server3.requests.count == 2)
    }

    @Test func stopsBeyondTenMegabytes() async throws {
        let (_, full) = images([Stub(json: String(repeating: "a", count: imageBytesMax))])
        #expect(try await full.download(fileId: "f1").count == imageBytesMax)
        let (_, over) = images([Stub(json: String(repeating: "a", count: imageBytesMax + 1))])
        await #expect(throws: FileTooLarge.self) { try await over.download(fileId: "f1") }
    }

    // MARK: - Giải mã thật

    private func png(_ width: Int, _ height: Int) -> Data {
        let out = NSMutableData()
        let dest = CGImageDestinationCreateWithData(out, UTType.png.identifier as CFString, 1, nil)!
        CGImageDestinationAddImage(dest, blankImage(width, height), nil)
        CGImageDestinationFinalize(dest)
        return out as Data
    }

    @Test func largeImageIsScaledKeepingRatio() throws {
        let image = try decodeScaled(png(4_000, 2_000), maxPixel: 1_000)
        #expect(image.width == 1_000 && image.height == 500)
    }

    @Test func tooManyPixelsOrBrokenFileIsAnError() {
        #expect(throws: FileTooLarge.self) { try decodeScaled(png(9_000, 9_000), maxPixel: 1_000) }
        #expect(throws: UnreadableImage.self) { try decodeScaled(Data("khong phai anh".utf8), maxPixel: 1_000) }
    }
}
