# DayHoc app native

App mobile của TeachHub (thương hiệu DayHoc) viết native từ 23/11/2026, theo ADR `TeachHub-ADR-Native-Mobile.md` (D25) trong repo docs. Android và iOS là hai codebase độc lập. Luật nghiệp vụ nằm ở backend (`teachhub-backend`), app chỉ hiển thị, lưu cache và hàng đợi ngoại tuyến.

| Thư mục | Nội dung |
| --- | --- |
| `android/` | Kotlin + Jetpack Compose, một module `:app`, flavor `development`, `staging`, `production` |
| `ios/` | Swift + SwiftUI, `DayHoc.xcodeproj`, cấu hình `Debug` (dev), `Staging`, `Release` (prod) |
| `tokens/teachhub.tokens.json` | Token DS v2 lấy từ Figma `kOMrSBbbMkgGSBTNnFV72z`, nguồn duy nhất cho màu, bo góc, khoảng cách |
| `tool/gen_tokens.py` | Sinh `TeachHubTokens.kt` và `TeachHubTokens.swift` từ file token |
| `fixtures/` | Ca kiểm thử JSON dùng chung cho outbox và đồng bộ (có từ NA-07) |

App Flutter cũ nằm ở repo `teachhub-app`, đóng băng tại `755626e` và sẽ bị xóa ở NA-13.

## Chuẩn bị môi trường

Cần có trước khi build lần đầu:

- JDK 21, với `JAVA_HOME` trỏ vào đúng thư mục đó.
- Android SDK, platform android-37 và build-tools, đặt `ANDROID_HOME`.
- Xcode cùng ít nhất một iOS Simulator, nếu làm iOS.
- Python 3.8 trở lên để chạy `tool/gen_tokens.py`.

Kiểm lại bằng:

```bash
python3 tool/doctor.py
```

Script soi từng mục, chỉ ra thứ còn thiếu kèm cách sửa, và thoát khác 0 khi có mục bắt buộc chưa đủ. Chạy trước khi build để lỗi toolchain hiện ra ngay, thay vì để Gradle hay xcodebuild báo khó hiểu.

## Chạy

Backend local chạy ở cổng 3000 (xem `teachhub-backend`).

```bash
cd android && ./gradlew installDevelopmentDebug
```

Flavor `development` gọi `http://10.0.2.2:3000/v1` (emulator). Với máy thật, chạy `adb reverse tcp:3000 tcp:3000` rồi đổi `API_URL` của flavor sang `http://localhost:3000/v1` trên máy mình, không commit.

```bash
open ios/DayHoc.xcodeproj
```

Cấu hình `Debug` gọi `http://localhost:3000/v1`, chạy được trên simulator.

## Bản phát hành iOS

```bash
cd ios && xcodebuild archive -project DayHoc.xcodeproj -scheme DayHoc -destination 'generic/platform=iOS' -archivePath build/DayHoc.xcarchive CURRENT_PROJECT_VERSION=42
```

- Số build mặc định 1, phiên bản mặc định `0.1.0`; đổi phiên bản bằng `MARKETING_VERSION=<x.y.z>`, giữ trùng `versionName` của Android. Mỗi lần tải lên App Store Connect, số build phải lớn hơn lần trước của cùng phiên bản.
- Dựng thử không ký: thêm `CODE_SIGNING_ALLOWED=NO`.
- Kiểm khói bản tối ưu với server giả: `xcodebuild test … -configuration Release ENABLE_TESTABILITY=YES 'SWIFT_ACTIVE_COMPILATION_CONDITIONS=$(inherited) DEBUG' -only-testing:DayHocUITests/RoleFlowUITests`.
- Crashlytics và push chỉ chạy khi có `ios/Config/Firebase/<cấu hình>/GoogleService-Info.plist`; bản Debug không gửi báo cáo sập. Khi có file, archive cũng tải dSYM lên Firebase, kết quả ở `upload-symbols.log` trong `.xcarchive`. Thiếu file thì build vẫn qua.
- `ios/DayHoc/Resources/PrivacyInfo.xcprivacy` khai dữ liệu app thu thập: thêm loại dữ liệu mới thì sửa cả file này và App Privacy trên App Store Connect.

## Bản phát hành Android

```bash
cd android && ./gradlew bundleProductionRelease -PversionCode=<số build>
```

- AAB ở `android/app/build/outputs/bundle/productionRelease/`, `mapping.txt` của R8 ở `android/app/build/outputs/mapping/productionRelease/`.
- `versionCode` lấy từ `-PversionCode` hoặc biến `DAYHOC_VERSION_CODE`, mặc định 2. Mỗi lần tải lên Play phải lớn hơn lần trước.
- Khóa ký đọc từ bốn biến môi trường: `DAYHOC_KEYSTORE_PATH` (đường dẫn tuyệt đối), `DAYHOC_KEYSTORE_PASSWORD`, `DAYHOC_KEY_ALIAS`, `DAYHOC_KEY_PASSWORD`. Thiếu cả bốn thì ra bản không ký, thiếu một phần thì build dừng và nêu tên biến. Không commit keystore hay mật khẩu.
- Crashlytics và push chỉ chạy khi flavor có `google-services.json`. Khi đó dựng bản release cũng tải `mapping.txt` lên Firebase nên cần mạng. Thiếu file thì build vẫn qua.
- CI dựng bản không ký và lưu `mapping.txt` để kiểm R8, không dùng bản đó để phát hành.

## Gate trước khi báo xong

```bash
python3 tool/gen_tokens.py --check
```

```bash
cd android && ./gradlew lint testDevelopmentDebugUnitTest assembleDevelopmentDebug
```

```bash
cd ios && xcodebuild test -project DayHoc.xcodeproj -scheme DayHoc -destination "platform=iOS Simulator,name=$(xcrun simctl list devices available | grep -m1 -oE 'iPhone [^(]+' | sed 's/ *$//')"
```

CI chạy cả ba ở `.github/workflows/ci.yml`.

## Quy ước

- Token màu, bo góc, khoảng cách đổi trên Figma thì sửa `tokens/teachhub.tokens.json`, chạy `tool/gen_tokens.py`, commit cả file sinh. Không sửa tay file sinh.
- Màn hình không viết màu, cỡ chữ, khoảng cách, bo góc rời. Component dùng chung nằm ở `core/designsystem` (Android) và `Core/DesignSystem` (iOS).
- Không import chéo giữa các không gian vai trò `teacher`, `parent`, `student`. Thứ dùng chung đặt ở `core`.
- Một feature làm Android trước, iOS theo sau, cùng danh sách màn và cùng ca kiểm thử.
