# Hướng dẫn Cài đặt & Kiểm thử trên Thiết bị thật (Android 10–15)

Tài liệu này hướng dẫn cài đặt APK debug của **Live Social Translator** (`com.livetrans.social`) lên điện thoại Android 10–15 và kiểm tra đầy đủ 6 kịch bản nghiệm thu trên ứng dụng **X (Twitter)**.

---

## 1. Cài đặt APK (Sideload)

File build đầu ra: `app/build/outputs/apk/debug/app-debug.apk`

### Cách 1: Cài qua ADB (khuyên dùng)
Kết nối điện thoại qua USB (đã bật **Gỡ lỗi USB / USB Debugging**) và chạy tại thư mục gốc repo:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Cách 2: Cài trực tiếp trên điện thoại
1. Copy file `app/build/outputs/apk/debug/app-debug.apk` vào bộ nhớ máy.
2. Mở file APK bằng trình quản lý tệp trên Android, bật **Cho phép cài đặt ứng dụng không xác định** nếu hệ thống yêu cầu, rồi chọn **Cài đặt**.

### Chuẩn bị nhanh trước khi test trên X
1. Mở **Live Social Translator** → kéo xuống mục **Gói ngôn ngữ Offline (ML Kit → Việt)** → bấm tải gói **Tiếng Trung (`zh`)** để sẵn sàng dịch offline.
2. Kiểm tra mục **Ứng dụng cho phép dịch (Allowlist)**: **X (Twitter)** (`com.twitter.android`) đã được bật sẵn mặc định.

---

## 2. Checklist Kiểm thử 6 Kịch bản Nghiệm thu trên X / Twitter

### Case 1: Chế độ dịch chữ mặc định chỉ cần Accessibility + Overlay (không hỏi `MediaProjection`)
- **Thao tác:**
  1. Mở app lần đầu → tại màn hình **Thiết lập quyền sử dụng**, hoàn tất **1. Bật Accessibility Service** và **2. Cấp quyền Vẽ đè ứng dụng khác**.
  2. Bấm **Sẵn sàng — Vào Cài đặt**, nhấn **Bật bong bóng nổi** và **Bật dịch live ngay** (hoặc chạm bong bóng nổi / Quick Settings tile **Dịch Live MXH**).
- **Kết quả mong đợi:**
  - Tuyệt đối **không** xuất hiện hộp thoại xin quyền quay/chụp màn hình (`MediaProjection`).
  - Công tắc **Dịch chữ trong ảnh (OCR)** mặc định ở trạng thái **Tắt**.

### Case 2: Cuộn feed X tiếng Trung ẩn thẻ ngay và dịch khi dừng cuộn (< 300 ms offline)
- **Thao tác:**
  1. Tắt Wi-Fi/4G (tuỳ chọn, để kiểm chứng chạy offline) sau khi đã tải gói tiếng Trung (`zh`).
  2. Mở ứng dụng **X**, đảm bảo bong bóng nổi đang ở trạng thái **LIVE**, rồi cuộn qua các bài viết tiếng Trung.
- **Kết quả mong đợi:**
  - Ngay khi bắt đầu vuốt cuộn, toàn bộ thẻ dịch hiện tại biến mất lập tức (không bị trôi lệch theo feed).
  - Sau khi dừng cuộn (mặc định debounce ~300 ms), bản dịch tiếng Việt hiện lên gần như tức thì (< 300 ms xử lý offline).

### Case 3: Cuộn tự nhiên và chạm vào bài viết/link vẫn mượt (`1A` thẻ không chặn cảm ứng)
- **Thao tác:**
  1. Khi các thẻ dịch đang phủ trên tweet, thử đặt ngón tay trực tiếp lên vùng chữ của thẻ dịch để cuộn lên/xuống.
  2. Chạm trực tiếp vào vùng thẻ dịch để mở tweet chi tiết, bấm vào hashtag, đường link hoặc ảnh bên dưới.
- **Kết quả mong đợi:**
  - Feed X cuộn mượt như bình thường, mọi thao tác chạm đều xuyên qua thẻ dịch tới đúng thành phần của X bên dưới.
  - Chỉ cụm chip điều khiển nhỏ ở góc thẻ (`AI | Gốc | ⋯`) mới nhận thao tác chạm.

### Case 4: Bài đăng `zh → vi` dài nằm gọn trong khung bài viết kèm `...` và mở popup đầy đủ khi chạm chip góc (`2A`)
- **Thao tác:**
  1. Tìm một bài viết tiếng Trung dài nhiều dòng (có thể tăng **Tỉ lệ cỡ chữ** trong mục **Hiển thị thẻ dịch (Overlay)** để dễ kiểm tra tràn dòng).
  2. Chạm nút **`⋯`** trên chip góc của thẻ dịch đó.
  3. Thử nút **Hiện bản gốc** / **Ẩn bản gốc** trong popup, và thử chạm nút **`Gốc`** trên chip góc.
- **Kết quả mong đợi:**
  - Văn bản dịch trên thẻ luôn nằm gọn trong khung bài viết gốc, tự cắt bớt với dấu **`...`** ở cuối, không tràn đè sang tweet kế tiếp.
  - Chạm **`⋯`** mở popup chi tiết hiển thị đầy đủ toàn bộ bản dịch (cho phép bôi đen/sao chép) và tùy chọn xem văn bản gốc. Chạm **`Gốc`** bật/tắt nhanh chế độ xem gốc/bản dịch ngay trên feed.

### Case 5: Chạm chip `AI` trả về tiếng Việt tự nhiên + ghi chú tiếng lóng (và báo lỗi tiếng Việt rõ ràng khi thiếu/sai key)
- **Thao tác:**
  1. **Khi chưa nhập API Key hoặc cố tình nhập key sai:** Chạm chip **`AI`** trên một bài viết (hoặc bấm **Dịch bằng AI** trong popup).
  2. **Khi đã lưu API Key hợp lệ** (Gemini hoặc OpenAI-compatible trong mục **Cấu hình AI API (Dịch tự nhiên theo yêu cầu)**): Bấm **Test kết nối**, quay lại X và chạm chip **`AI`** trên một bài viết có từ lóng/thành ngữ mạng Trung Quốc.
- **Kết quả mong đợi:**
  - Thiếu/sai key: Hiển thị thông báo lỗi tiếng Việt rõ ràng (hướng dẫn kiểm tra API Key), không văng app và vẫn giữ nguyên bản dịch offline.
  - Key hợp lệ: Trả về bản dịch tiếng Việt tự nhiên theo văn phong đã chọn, kèm phần **Giải thích tiếng lóng & ngữ cảnh** trong popup chi tiết.

### Case 6: Bật "Dịch chữ trong ảnh (OCR)" xin quyền `MediaProjection`, dịch meme không trùng lặp chữ bài đăng và tắt/thu hồi quyền sạch sẽ
- **Thao tác:**
  1. Bật công tắc **Dịch chữ trong ảnh (OCR)** trong Cài đặt (hoặc chạm/nhấn giữ phần menu của bong bóng nổi → chọn **Dịch ảnh (OCR)**).
  2. Cấp quyền quay/chụp màn hình (`MediaProjection`) khi hệ thống hỏi.
  3. Mở một tweet có ảnh/meme chứa chữ tiếng Trung kèm caption tiếng Trung phía trên.
  4. Sau đó tắt **Dịch chữ trong ảnh (OCR)** trong app (hoặc thu hồi/dừng chia sẻ màn hình từ thanh thông báo hệ thống) và tiếp tục cuộn feed chữ trên X.
- **Kết quả mong đợi:**
  - Chỉ xin quyền `MediaProjection` ở bước bật OCR; viền bong bóng nổi đổi màu báo hiệu OCR đang hoạt động.
  - Chữ trong ảnh/meme được OCR và hiển thị thẻ dịch tại vùng ảnh, **không** tạo thẻ OCR trùng lặp đè lên phần caption chữ đã được Accessibility dịch.
  - Khi tắt hoặc thu hồi quyền OCR, dịch vụ chụp màn hình dừng sạch sẽ, trạng thái OCR trở về **Tắt**, và chế độ **dịch bài đăng chữ (Accessibility)** vẫn hoạt động bình thường không bị gián đoạn.
