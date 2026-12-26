import Foundation
import os
import Testing
import ImageIO
import UIKit
import UniformTypeIdentifiers
@testable import DayHoc

/// FilesDataSource giả: ghi lại thứ tự gọi; kho từ chối `putFails` lần đầu.
final class FakeFiles: FilesDataSource, @unchecked Sendable {
    private let lock = NSLock()
    private var _calls: [String] = []
    private var n = 0
    var putFails = 0
    var uploadError: (any Error)?
    var completeError: (any Error)?
    var calls: [String] { lock.withLock { _calls } }

    func uploadUrl(_ body: UploadUrlBody, key: String) async throws -> UploadUrlDTO {
        let id: String = try lock.withLock {
            _calls.append("upload-url")
            if let uploadError { throw uploadError }
            n += 1
            return "f\(n)"
        }
        return UploadUrlDTO(fileId: id, uploadUrl: "https://s3.example.invalid/\(id)", headers: ["Content-Type": body.mimeType],
                            expiresAt: "2027-01-05T09:22:00+07:00")
    }

    func complete(fileId: String) async throws -> FileRecordDTO {
        try lock.withLock {
            _calls.append("complete:\(fileId)")
            if let completeError { throw completeError }
        }
        return FileRecordDTO(id: fileId, status: "ready")
    }

    func put(url: URL, headers: [String: String], data: Data) async throws {
        try lock.withLock {
            _calls.append("put:\(url.lastPathComponent)")
            if putFails > 0 {
                putFails -= 1
                throw StorageRejected(status: 403)
            }
        }
    }
}

/// #46b, cùng ca với `PaymentClaimTest` và `FileUploaderTest` bên Android.
@MainActor
struct PaymentClaimTests {
    private let source = FakeParentSource()
    private let files = FakeFiles()
    private let online = FakeOnline()
    private let jpeg = PickedFile(data: Data(count: 1_000), mimeType: "image/jpeg", fileName: "IMG_0612.jpg")

    private func model() -> PaymentClaimModel {
        PaymentClaimModel(source: source, uploader: FileUploader(source: files), invoiceId: "i1", connectivity: online)
    }

    private func http(_ status: Int, _ code: String) -> APIError { APIError(kind: .http, status: status, code: code) }

    private nonisolated static func validation(field: String) -> APIError {
        APIError(status: 422, body: Data(#"{"code":"VALIDATION_FAILED","message":"","requestId":"t","errors":{"\#(field)":["x"]}}"#.utf8), retryAfterHeader: nil)
    }

    @Test func validatesTypeAndTenMegabytes() {
        #expect(receiptProblem(mimeType: "image/jpeg", size: 10_000_000) == nil)
        #expect(receiptProblem(mimeType: "image/png", size: 1) == nil)
        #expect(receiptProblem(mimeType: "image/HEIC", size: 500) == nil)
        #expect(receiptProblem(mimeType: "image/jpeg", size: 10_000_001) == .tooLarge(10_000_001))
        #expect(receiptProblem(mimeType: "image/webp", size: 100) == .type)
        #expect(receiptProblem(mimeType: "image/jpeg", size: 0) == .type)
        #expect(formatMegabytes(14_200_000) == "14,2 MB")
    }

    @Test func receiptIsReencodedWithoutMetadataAndKeepsOrientation() throws {
        // JPEG 40×20 có GPS, hãng máy, giờ chụp, xoay 90° (EXIF 6: hiển thị đứng 20×40).
        let source = try #require(UIGraphicsImageRenderer(size: CGSize(width: 40, height: 20), format: {
            let f = UIGraphicsImageRendererFormat(); f.scale = 1; return f
        }()).image { _ in }.cgImage)
        let data = NSMutableData()
        let dest = try #require(CGImageDestinationCreateWithData(data, UTType.jpeg.identifier as CFString, 1, nil))
        let props: [CFString: Any] = [
            kCGImagePropertyOrientation: 6,
            kCGImagePropertyGPSDictionary: [kCGImagePropertyGPSLatitude: 21.0, kCGImagePropertyGPSLatitudeRef: "N"],
            kCGImagePropertyTIFFDictionary: [kCGImagePropertyTIFFMake: "TestMaker"],
            kCGImagePropertyExifDictionary: [kCGImagePropertyExifDateTimeOriginal: "2026:12:01 09:00:00"],
        ]
        CGImageDestinationAddImage(dest, source, props as CFDictionary)
        #expect(CGImageDestinationFinalize(dest))
        #expect(metadata(data as Data)[kCGImagePropertyGPSDictionary] != nil)

        let out = receiptJpeg(from: data as Data)
        #expect(out.mimeType == "image/jpeg")
        #expect(out.fileName == "bien-lai.jpg")
        let meta = metadata(out.data)
        #expect(meta[kCGImagePropertyGPSDictionary] == nil)
        #expect((meta[kCGImagePropertyTIFFDictionary] as? [CFString: Any])?[kCGImagePropertyTIFFMake] == nil)
        #expect((meta[kCGImagePropertyExifDictionary] as? [CFString: Any])?[kCGImagePropertyExifDateTimeOriginal] == nil)
        #expect(meta[kCGImagePropertyPixelWidth] as? Int == 20)
        #expect(meta[kCGImagePropertyPixelHeight] as? Int == 40)
        #expect(receiptJpeg(from: Data([1, 2, 3])).size == 0)
    }

    private func metadata(_ data: Data) -> [CFString: Any] {
        guard let src = CGImageSourceCreateWithData(data as CFData, nil) else { return [:] }
        return CGImageSourceCopyPropertiesAtIndex(src, 0, nil) as? [CFString: Any] ?? [:]
    }

    @Test func noteLimitCountsUtf16() {
        let m = model()
        m.setNote(String(repeating: "😀", count: 200))
        #expect(m.note.utf16.count == 300)
        #expect(m.note.count == 150)
        m.setNote(String(repeating: "a", count: 299) + "😀")
        #expect(m.note.utf16.count == 299)
    }

    @Test func uploadStageErrorsAreNotTakenAsClaimed() async {
        let m = model()
        m.open(remaining: 1)
        m.pick(jpeg)
        // `complete` báo CONFLICT_STALE hai lần (kho chưa có tệp): lỗi tải ảnh, không đóng sheet.
        files.completeError = http(409, "CONFLICT_STALE")
        await m.send()
        #expect(m.error == .upload)
        #expect(m.notice == nil)
        #expect(m.isOpen)
        files.completeError = nil
        files.uploadError = http(409, ParentAPI.invoiceNotPayable)
        await m.send()
        #expect(m.error == .upload)
        #expect(m.notice == nil)
        files.uploadError = http(422, "FILE_TYPE_NOT_ALLOWED")
        await m.send()
        #expect(m.error == .invalidPhoto)
        files.uploadError = CancellationError()
        await m.send()
        #expect(m.error == nil)
        #expect(source.claimBodies.isEmpty)
    }

    @Test func openPrefillsRemainingAndSendNeedsValidPhoto() {
        let m = model()
        m.open(remaining: 2_500_000)
        #expect(m.isOpen)
        #expect(m.amount == "2500000")
        #expect(!m.canSend)
        m.pick(PickedFile(data: Data(count: 10), mimeType: "image/gif", fileName: "a.gif"))
        #expect(m.problem == .type)
        #expect(!m.canSend)
        m.pick(nil)
        #expect(m.photo?.fileName == "a.gif")
        m.pick(jpeg)
        #expect(m.problem == nil)
        #expect(m.canSend)
        m.setAmount("0")
        #expect(m.amount == "")
        m.setAmount("1.200.000đ")
        #expect(m.amount == "1200000")
        m.setAmount("500.000,00")
        #expect(m.amount == "500000")
        for tooMuch in ["100000000001", String(repeating: "9", count: 30)] {
            m.setAmount(tooMuch) // quá trần: không nhận, không cắt
            #expect(m.amount == "500000")
        }
        m.setAmount("100000000000")
        #expect(m.amount == "100000000000")
        m.setNote(String(repeating: "x", count: 400))
        #expect(m.note.count == PaymentClaimModel.noteMax)
    }

    @Test func sendUploadsThenClaimsAndCloses() async {
        let m = model()
        m.open(remaining: 2_500_000)
        m.pick(jpeg)
        m.setNote("  Chuyển lúc 9h  ")
        await m.send()
        #expect(files.calls == ["upload-url", "put:f1", "complete:f1"])
        #expect(source.calls == ["claim:i1"])
        #expect(source.claimBodies == [PaymentClaimBody(receiptFileId: "f1", amount: 2_500_000, note: "Chuyển lúc 9h")])
        #expect(!m.isOpen)
        #expect(m.notice == .sent)
        #expect(m.noticeCount == 1)
    }

    @Test func emptyAmountAndNoteAreOmitted() async throws {
        let m = model()
        m.open(remaining: 0)
        m.pick(jpeg)
        await m.send()
        #expect(source.claimBodies == [PaymentClaimBody(receiptFileId: "f1")])
        let json = try JSONEncoder().encode(PaymentClaimBody(receiptFileId: "f1"))
        #expect(String(decoding: json, as: UTF8.self) == #"{"receiptFileId":"f1"}"#)
    }

    @Test func networkRetryKeepsKeyWithoutReupload() async {
        let m = model()
        m.open(remaining: 2_500_000)
        m.pick(jpeg)
        source.claim = { _ in throw APIError(kind: .offline) }
        await m.send()
        #expect(m.error == .network)
        #expect(m.isOpen)
        await m.send()
        #expect(files.calls.filter { $0 == "upload-url" }.count == 1)
        #expect(source.claimKeys[0] == source.claimKeys[1])

        m.setAmount("2000000")
        source.claim = { _ in PaymentClaimDTO(id: "pc1", invoiceId: "i1", status: "pending", amount: 2_000_000) }
        await m.send()
        #expect(source.claimKeys[2] != source.claimKeys[1])
        #expect(m.notice == .sent)
    }

    @Test func changingPhotoUploadsAgain() async {
        let m = model()
        m.open(remaining: 1)
        m.pick(jpeg)
        source.claim = { _ in throw APIError(kind: .timeout) }
        await m.send()
        m.pick(PickedFile(data: Data(count: 5), mimeType: "image/png", fileName: "b.png"))
        await m.send()
        #expect(files.calls.filter { $0 == "upload-url" }.count == 2)
        #expect(source.claimBodies.last?.receiptFileId == "f2")
    }

    @Test func expiredUrlIsRequestedAgainThenUploadErrorAfterTwoRejections() async {
        files.putFails = 1
        let m = model()
        m.open(remaining: 1)
        m.pick(jpeg)
        await m.send()
        #expect(files.calls == ["upload-url", "put:f1", "upload-url", "put:f2", "complete:f2"])
        #expect(source.claimBodies.single?.receiptFileId == "f2")

        files.putFails = 2
        let m2 = model()
        m2.open(remaining: 1)
        m2.pick(jpeg)
        await m2.send()
        #expect(m2.error == .upload)
        #expect(source.claimBodies.count == 1)
    }

    @Test func uploadUrlErrors() async {
        let m = model()
        m.open(remaining: 1)
        m.pick(jpeg)
        files.uploadError = http(429, "RATE_LIMITED")
        await m.send()
        #expect(m.error == .rateLimited)
        #expect(files.calls == ["upload-url"])
        #expect(source.claimBodies.isEmpty)
        files.uploadError = http(422, "FILE_TOO_LARGE")
        await m.send()
        #expect(m.error == .invalidPhoto)
        files.uploadError = APIError(kind: .offline)
        await m.send()
        #expect(m.error == .network)
    }

    @Test func conflictsCloseValidationReuploadsRateLimit() async {
        let m = model()
        m.open(remaining: 1)
        m.pick(jpeg)
        source.claim = { _ in throw APIError(kind: .http, status: 409, code: ParentAPI.invoiceNotPayable) }
        await m.send()
        #expect(m.notice == .notPayable)
        #expect(!m.isOpen)

        m.open(remaining: 1)
        m.pick(jpeg)
        source.claim = { _ in throw APIError(kind: .http, status: 409, code: "CONFLICT_STALE") }
        await m.send()
        #expect(m.notice == .alreadyClaimed)
        #expect(m.noticeCount == 2)

        m.open(remaining: 1)
        m.pick(jpeg)
        // 422 về biên lai: bỏ tệp đã tải, lần sau tải lại.
        source.claim = { _ in throw Self.validation(field: "receiptFileId") }
        await m.send()
        #expect(m.error == .invalidPhoto)
        let uploads = files.calls.filter { $0 == "upload-url" }.count
        source.claim = { _ in throw APIError(kind: .http, status: 429, code: "RATE_LIMITED") }
        await m.send()
        #expect(files.calls.filter { $0 == "upload-url" }.count == uploads + 1)
        #expect(m.error == .rateLimited)
        // 422 khác (số tiền, lời nhắn): giữ tệp đã tải.
        source.claim = { _ in throw Self.validation(field: "amount") }
        await m.send()
        #expect(m.error == .validation)
        await m.send()
        #expect(files.calls.filter { $0 == "upload-url" }.count == uploads + 1)
        // Lỗi bị từ chối hẳn: lần gửi sau khóa mới. Riêng sau 429 (lần 4) thì giữ khóa.
        let k = source.claimKeys
        #expect(k.count == 6)
        #expect(k[3] == k[4])
        #expect(Set(k).count == 5)
    }

    @Test func consentRequiredClosesScreen() async {
        let m = model()
        m.open(remaining: 1)
        m.pick(jpeg)
        source.claim = { _ in throw APIError(status: 403, body: Data(#"{"code":"CONSENT_REQUIRED","message":"","requestId":"t","details":{"termsVersion":"2026-12-01"}}"#.utf8), retryAfterHeader: nil) }
        await m.send()
        #expect(m.consentRequired)
        #expect(!m.isOpen)
    }

    @Test func offlineBlocksSend() async {
        online.set(false)
        let m = model()
        m.open(remaining: 1)
        m.pick(jpeg)
        #expect(m.offline)
        #expect(!m.canSend)
        await m.send()
        #expect(files.calls.isEmpty)
    }
}

/// `upload-urls` → PUT → `complete` qua APIClient thật, máy chủ giả MockServer (API và "kho S3" cùng host, khác đường dẫn).
struct FileUploaderTests {
    private let file = PickedFile(data: Data([1, 2, 3, 4]), mimeType: "image/jpeg", fileName: "bien-lai.jpg")

    private func server(putStatuses: [Int] = [200], completeStale: Bool = false) -> MockServer {
        let puts = OSAllocatedUnfairLock(initialState: putStatuses)
        let tickets = OSAllocatedUnfairLock(initialState: 0)
        let stale = OSAllocatedUnfairLock(initialState: completeStale)
        let host = OSAllocatedUnfairLock(initialState: "")
        let s = MockServer { request in
            let path = request.url?.path ?? ""
            switch (request.httpMethod ?? "", path) {
            case ("POST", "/v1/files/upload-urls"):
                let n = tickets.withLock { $0 += 1; return $0 }
                let h = host.withLock { $0 }
                return Stub(status: 201, json: #"{"fileId":"f\#(n)","uploadUrl":"https://\#(h)/s3/f\#(n)?X-Amz-Signature=x","method":"PUT","headers":{"Content-Type":"image/jpeg"},"expiresAt":"2027-01-05T09:22:00+07:00"}"#)
            case ("PUT", _):
                return Stub(status: puts.withLock { $0.isEmpty ? 200 : $0.removeFirst() })
            case ("POST", let p) where p.hasSuffix("/complete"):
                if stale.withLock({ let v = $0; $0 = false; return v }) { return .error(409, "CONFLICT_STALE") }
                let id = p.split(separator: "/")[2]
                return Stub(status: 200, json: #"{"id":"\#(id)","purpose":"receipt","entityId":"i1","fileName":"bien-lai.jpg","mimeType":"image/jpeg","sizeBytes":4,"status":"ready","createdAt":"2027-01-05T09:12:00+07:00"}"#)
            default:
                return Stub(status: 404)
            }
        }
        host.withLock { $0 = s.host }
        return s
    }

    private func uploader(_ s: MockServer) -> FileUploader {
        FileUploader(source: FilesAPI(api: s.makeClient(tokenStore: InMemoryTokenStore(Tokens(accessToken: "at", refreshToken: "rt")))))
    }

    @Test func asksPutsWithoutTokenThenCompletes() async throws {
        let s = server()
        #expect(try await uploader(s).upload(purpose: FilesAPI.purposeReceipt, entityId: "i1", file: file) == "f1")
        let r = s.requests
        #expect(r.map { "\($0.httpMethod ?? "") \($0.url?.path ?? "")" } == ["POST /v1/files/upload-urls", "PUT /s3/f1", "POST /v1/files/f1/complete"])
        #expect(r[0].value(forHTTPHeaderField: "Authorization") == "Bearer at")
        #expect(r[0].value(forHTTPHeaderField: "Idempotency-Key") != nil)
        #expect(r[1].value(forHTTPHeaderField: "Authorization") == nil)
        #expect(r[1].value(forHTTPHeaderField: "x-client-info") == nil)
        #expect(r[1].value(forHTTPHeaderField: "Content-Type") == "image/jpeg")
    }

    @Test func expiredUrlRequestsNewOneWithNewKey() async throws {
        let s = server(putStatuses: [403, 200])
        #expect(try await uploader(s).upload(purpose: FilesAPI.purposeReceipt, entityId: "i1", file: file) == "f2")
        let asks = s.requests(to: "files/upload-urls")
        #expect(asks.count == 2)
        #expect(asks[0].value(forHTTPHeaderField: "Idempotency-Key") != asks[1].value(forHTTPHeaderField: "Idempotency-Key"))
    }

    @Test func completeStaleRetriesOnce() async throws {
        let s = server(completeStale: true)
        #expect(try await uploader(s).upload(purpose: FilesAPI.purposeReceipt, entityId: "i1", file: file) == "f2")
        #expect(s.requests.count == 6)
    }

    @Test func twoRejectionsThrowStorageRejected() async {
        let s = server(putStatuses: [403, 403])
        await #expect(throws: StorageRejected(status: 403)) {
            try await uploader(s).upload(purpose: FilesAPI.purposeReceipt, entityId: "i1", file: file)
        }
        #expect(s.requests.count == 4)
    }
}
