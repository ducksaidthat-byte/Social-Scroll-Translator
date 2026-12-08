# Thiết kế: App Android Dịch Live Mạng Xã Hội (Hướng 1 — Accessibility + Hybrid Engine)

**Ngày:** 2026-12-08  
**Trạng thái:** Sẵn sàng phê duyệt  
**Nền tảng mục tiêu:** Android (ưu tiên trước; iOS nằm ngoài phạm vi giai đoạn này)

---

## 1. Mục tiêu & Lý do (Intent & Why)

Khi lướt các mạng xã hội nước ngoài (điển hình là X/Twitter với nhiều bài đăng tiếng Trung), người dùng hiện phải copy từng đoạn chữ rồi chuyển sang Google Translate để hiểu nội dung. Thao tác này làm đứt mạch đọc và tốn thời gian.

Mục tiêu của dự án là xây dựng một **app Android gọn nhẹ, chạy nền theo ngữ cảnh**, cho phép:
- **Dịch tự động theo thời gian thực (live)** ngay khi đang lướt bảng tin mà không cần copy hay rời khỏi app mạng xã hội.
- **Nhanh, miễn phí mặc định, ít tốn pin** cho thao tác lướt liên tục hàng ngày.
- **Có lớp dịch thông minh bằng AI theo yêu cầu** cho các bài chứa nhiều tiếng lóng, viết tắt hoặc ngữ cảnh khó hiểu.
- **Tùy biến bật/tắt dịch chữ trong ảnh/meme** để giữ máy nhẹ khi chỉ cần đọc bài viết dạng chữ.

---

## 2. Mục tiêu cụ thể, Ngoài phạm vi & Phản mục tiêu

### Mục tiêu (Goals)
1. **Dịch live mượt khi lướt bài đăng:** Đọc nội dung văn bản bài đăng trực tiếp qua Android `AccessibilityService`, tự ẩn lớp dịch khi đang cuộn và hiển thị bản dịch ngay khi dừng cuộn (mục tiêu độ trễ < 300ms với bộ dịch offline).
2. **Kiến trúc dịch Hybrid (ML Kit + AI API):**
   - Mặc định dùng **Google ML Kit Language ID + ML Kit Translate** chạy hoàn toàn offline trên máy (miễn phí, không cần mạng sau khi tải gói ngôn ngữ).
   - Cho phép người dùng nhập **API key cá nhân** (mặc định hỗ trợ Gemini Flash và endpoint tương thích OpenAI) để bấm dịch lại những bài cần độ tự nhiên/tiếng lóng cao.
3. **Dịch chữ trong ảnh là tùy chọn (Opt-in):** Mặc định tắt. Khi người dùng bật toggle "Dịch ảnh", app mới xin quyền `MediaProjection` và dùng **ML Kit Text Recognition v2** để quét chữ trong ảnh/meme trên màn hình.
4. **Kiểm soát phạm vi hoạt động:** Chỉ kích hoạt trên các app trong danh sách cho phép (App Allowlist — ví dụ X `com.twitter.android`, cho phép thêm Threads, Reddit, Weibo, Xiaohongshu...) và bật/tắt nhanh qua bong bóng nổi.
5. **Tận dụng mẫu mã nguồn mở uy tín:** Tham khảo kiến trúc và tái sử dụng các pattern đã kiểm chứng từ `ervareza/screen-translator` (bắt sự kiện cuộn qua Accessibility) và `Tensorlong/screen-trans` (overlay Jetpack Compose & đa engine dịch) trên một khung project sạch.

### Ngoài phạm vi (Non-Goals — Giai đoạn 1)
- Phiên bản iOS (Apple không cho phép vẽ đè hệ thống và đọc UI xuyên app).
- Dịch giọng nói, phụ đề video trực tiếp hoặc tính năng học từ vựng (Anki/từ điển).
- Backend server riêng để bán gói thuê bao hoặc làm proxy API (người dùng tự cung cấp API key cho phần AI).
- Tối ưu chuyên biệt cho game 3D hoặc đọc manga toàn màn hình (không inpainting xóa nền bong bóng thoại truyện tranh).

### Phản mục tiêu (Anti-Goals — Những thứ làm app thất bại dù chạy đúng kỹ thuật)
- **Giật, lag hoặc chặn thao tác cuộn** trên X/mạng xã hội khi lớp phủ đang bật.
- **Bị hỏi lại quyền quay màn hình (`MediaProjection`) mỗi ngày** trong chế độ mặc định chỉ dịch bài đăng chữ.
- **Đè chữ dịch loạn xạ** lên tên tài khoản, nút Like/Retweet, thanh điều hướng hoặc đoạn chữ vốn đã là tiếng Việt.
- **Gọi AI API tự động cho mọi bài lướt qua** gây đốt tiền API của người dùng ngoài ý muốn.

---

## 3. Các ràng buộc kỹ thuật (Constraints)

- **Android API Level:** Hỗ trợ từ **Android 10 (API 29)** trở lên, target **Android 14/15 (API 34/35)**.
- **Quyền hệ thống:**
  - `BIND_ACCESSIBILITY_SERVICE`: Đọc cây giao diện (`AccessibilityNodeInfo`) và sự kiện cuộn (`TYPE_VIEW_SCROLLED`, `TYPE_WINDOW_CONTENT_CHANGED`).
  - `SYSTEM_ALERT_WINDOW`: Vẽ bong bóng điều khiển nổi và thẻ văn bản dịch đè lên app khác qua `WindowManager`.
  - `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_MEDIA_PROJECTION` (Android 14+): **Chỉ** khởi chạy và xin quyền khi người dùng chủ động bật chế độ "Dịch chữ trong ảnh".
- **Quyền riêng tư:** Dữ liệu màn hình ở chế độ mặc định được xử lý 100% cục bộ trên máy. Trong Giai đoạn 1, AI API **chỉ chạy thủ công theo yêu cầu** — chỉ đoạn văn bản (hoặc tập bài trên màn hình hiện tại) khi người dùng chủ động bấm nút `AI` mới được gửi tới nhà cung cấp AI đã cấu hình; không bao giờ tự động gọi AI trong lúc cuộn.
- **Cài đặt & phân phối:** Hướng tới cài đặt cá nhân / sideload APK trước (do Google Play xét duyệt rất chặt `AccessibilityService` đọc màn hình).

---

## 4. Các hướng tiếp cận đã cân nhắc (Approaches)

| Tiêu chí | Hướng 1: `AccessibilityService` mặc định + `MediaProjection` OCR tùy chọn *(Đã chọn)* | Hướng 2: Fork thẳng repo OCR toàn màn hình (`Tensorlong/screen-trans` / `c9r-dev/home-translate`) |
|---|---|---|
| **Cách trích xuất chữ** | Đọc trực tiếp text node của bài đăng; chỉ chụp màn hình OCR khi bật toggle dịch ảnh. | Chụp màn hình liên tục và chạy OCR cho toàn bộ màn hình. |
| **Độ chính xác chữ Trung** | 100% chính xác trên text bài đăng (không lỗi nhận diện nét nhỏ). | Phụ thuộc chất lượng OCR, dễ nhận nhầm chữ Hán nhỏ hoặc font lạ. |
| **Pin & độ mượt khi lướt** | Nhẹ, ít hao pin, phản hồi nhanh khi dừng cuộn. | Tốn CPU/GPU và pin hơn do chụp & OCR lặp lại. |
| **Trải nghiệm quyền Android 14+** | Không cần cấp lại quyền quay màn hình mỗi phiên khi chỉ dịch bài đăng. | Phải bấm chấp nhận hộp thoại `MediaProjection` mỗi lần bật lại dịch vụ. |
| **Tốc độ dựng ban đầu** | Tốn thêm chút công dựng khung sạch (nhưng code gọn, dễ bảo trì lâu dài). | Nhanh ra bản chạy thử nhất, nhưng phải gánh và cắt bớt code thừa (game/manga). |

**Lý do chọn Hướng 1:** Khớp trực tiếp với tình huống sử dụng chính (lướt X đọc bài đăng chữ, ít hao pin, mượt, không bị phiền bởi hộp thoại quyền quay màn hình hàng ngày) trong khi vẫn giữ cửa mở cho dịch chữ trong ảnh khi cần.

---

## 5. Thiết kế hệ thống (Những phần đã chốt & Kiến trúc đề xuất)

### 5.1 Công nghệ cốt lõi *(Đề xuất của kiến trúc sư — người dùng có thể đổi nếu muốn)*
- **Ngôn ngữ & UI:** Kotlin, Jetpack Compose (Material 3) cho màn hình cấu hình và overlay nổi.
- **Kiến trúc:** Modular sạch theo 4 lớp: `accessibility` (trích xuất text & bắt cuộn), `ocr` (chụp màn hình & OCR tùy chọn), `translation` (Language ID + ML Kit + AI API + Cache), `overlay` (bong bóng nổi & lớp thẻ dịch).
- **Lưu trữ cấu hình:** Jetpack DataStore (Preferences) + EncryptedSharedPreferences / Android Keystore cho API key.

### 5.2 Luồng hoạt động chính — Chế độ Bài đăng chữ (Mặc định)
1. Người dùng bật dịch vụ qua bong bóng nổi (hoặc Quick Settings Tile) và mở app thuộc Allowlist (ví dụ: X).
2. `AccessibilityService` lắng nghe sự kiện:
   - Khi nhận `TYPE_VIEW_SCROLLED`: **ẩn ngay lớp thẻ dịch hiện tại** để tránh chữ dịch trượt lệch khỏi bài gốc trong lúc cuộn.
   - Khi không còn sự kiện cuộn sau khoảng chờ ngắn (debounce ~250–350ms): duyệt cây `AccessibilityNodeInfo` của cửa sổ đang hoạt động.
3. **Bộ lọc bài đăng (Post Text Filter):**
   - Chỉ lấy các node hiển thị trên màn hình (bounding box hợp lệ, không nằm trong thanh status bar / bottom navigation bar).
   - Loại bỏ nhiễu: chuỗi quá ngắn (icon, số lượt like/retweet, timestamp như `2h`, `@username` đơn lẻ, URL thuần).
   - Dùng **ML Kit Language Identification**: bỏ qua các đoạn đã là ngôn ngữ đích (tiếng Việt) để giữ nguyên giao diện sạch.
4. **Dịch & Cache:**
   - Tra cứu **LRU Cache trong RAM** theo `(hash(text gốc), ngôn ngữ đích, engine)`. Nếu đã dịch rồi (người dùng cuộn lên xuống lại), trả về tức thì.
   - Nếu chưa có: gọi **ML Kit Translate** bất đồng bộ (ưu tiên ngôn ngữ nguồn phát hiện được, mặc định tải sẵn gói `zh -> vi`, `en -> vi`, cho phép tải thêm `ja`, `ko`).
5. **Hiển thị Overlay & Tương tác (Chốt theo 1A & 2A):**
   - **Tách 2 lớp `WindowManager` để không cản cuộn (1A):**
     - **Lớp thẻ dịch (`FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`):** Toàn bộ phần nền và chữ dịch trên bài đăng **xuyên cảm ứng 100%**, đảm bảo thao tác vuốt cuộn, mở bài viết hoặc bấm link trên X hoạt động mượt như gốc.
     - **Lớp chip thao tác góc bài (pooled mini-windows nhận cảm ứng):** Mỗi bài đang hiển thị có 1 chip nhỏ đặt ở góc an toàn (tránh vùng nút Like/Retweet/Menu của X) cho phép bấm nhanh `AI`, `Gốc` (ẩn/hiện thẻ của riêng bài đó) hoặc mở rộng xem đầy đủ.
   - **Kiểm soát độ dài chữ Việt & Popup chi tiết (2A):**
     - Thẻ dịch luôn **nằm gọn trong khung `Rect` của bài gốc**, tự co cỡ chữ xuống ngưỡng tối thiểu dễ đọc; nếu bản dịch vẫn dài hơn khung (thường gặp với `zh → vi`) thì cắt gọn bằng `...` và hiển thị dấu hiệu mở rộng trên chip góc.
     - Khi người dùng bấm nút **`AI`** trên chip góc (hoặc bấm mở rộng thẻ bị cắt gọn): mở một **popup nổi có thể đóng nhanh (dismissible floating sheet)** hiển thị trọn vẹn bản dịch, chữ gốc và kết quả dịch tự nhiên + giải thích ngắn tiếng lóng từ AI API, đồng thời cập nhật lại bản dịch trong LRU cache.

### 5.3 Luồng hoạt động phụ — Chế độ Dịch chữ trong ảnh (Toggle bật/tắt)
1. Trong menu bong bóng nổi (hoặc màn hình Settings), có công tắc **"Dịch chữ trong ảnh (OCR)"** (mặc định: **Tắt**).
2. Khi người dùng bật công tắc này lần đầu trong phiên:
   - App mở hộp thoại hệ thống xin quyền `MediaProjection` và khởi chạy Foreground Service tương ứng.
3. Khi đang bật chế độ này và người dùng dừng cuộn (hoặc bấm nút "Quét ảnh" trên bong bóng nổi):
   - Chụp 1 khung hình hiện tại từ `MediaProjection`.
   - Loại bỏ các vùng `Rect` đã được `AccessibilityService` nhận diện là bài đăng chữ để **tránh dịch trùng**.
   - Chạy **ML Kit Text Recognition v2 (bộ nhận diện Chinese — xử lý đồng thời chữ Trung + Latin trong 1 lượt quét duy nhất)** trên phần vùng ảnh còn lại, sau đó đưa qua cùng pipeline dịch & overlay. *(Đề xuất của kiến trúc sư cho Giai đoạn 1: giới hạn OCR ở Trung + Latin để giữ APK gọn, quét 1 pass nhanh; bộ OCR tiếng Nhật/Hàn sẽ mở rộng ở Giai đoạn 2 nếu cần, trong khi dịch bài đăng chữ vẫn hỗ trợ đủ `zh/en/ja/ko → vi`.)*
4. Khi tắt công tắc, app dừng ngay `MediaProjection` và Foreground Service để giải phóng tài nguyên/pin.

### 5.4 Trải nghiệm người dùng & Màn hình chính
- **Màn hình thiết lập (Setup & Settings):**
  - Checklist cấp quyền từng bước rõ ràng (Accessibility, Vẽ đè ứng dụng khác — tách riêng quyền quay màn hình chỉ hỏi khi bật dịch ảnh).
  - Quản lý gói ngôn ngữ offline ML Kit (tải/xóa gói Trung, Anh, Nhật, Hàn → Việt).
  - Quản lý danh sách app cho phép (Allowlist, chọn sẵn X nếu có cài trên máy).
  - Cấu hình AI API: chọn nhà cung cấp (Gemini API / OpenAI-compatible URL), nhập API key, nút "Test kết nối", tùy chọn phong cách dịch (Sát nghĩa / Tự nhiên kiểu MXH).
  - Cài đặt hiển thị thẻ dịch: độ mờ nền, cỡ chữ, màu nền tự thích ứng Light/Dark mode.
- **Bong bóng nổi (Floating Bubble):**
  - Kéo thả dính cạnh màn hình, tự mờ nhẹ khi không chạm.
  - Chạm 1 lần: Bật / Tắt dịch live nhanh.
  - Chạm giữ (hoặc mở menu quạt nhỏ):
    - Toggle **Dịch chữ trong ảnh (OCR)**
    - Nút **Dịch toàn màn hình hiện tại bằng AI** (1 lần, không tự lặp)
    - Nút **Mở cài đặt**

---

## 6. Những điểm để dành cho bước lập kế hoạch & cài đặt (Left to the Builder)

Các chi tiết kỹ thuật sau không làm thay đổi định hướng sản phẩm và sẽ được quyết định tối ưu trong bước lập kế hoạch/cài đặt:
- Phiên bản cụ thể của Android Gradle Plugin, Kotlin, Compose BOM, ML Kit artifacts.
- Chiến lược tinh chỉnh bộ lọc heuristic cho node của X (ví dụ: gom nhóm các `TextView` con liền kề thành một khối bài đăng thống nhất thay vì vẽ nhiều ô nhỏ rời rạc).
- Thời gian debounce chính xác khi dừng cuộn (mặc định khởi điểm 300ms, có thể cho thanh trượt chỉnh trong Settings nếu cần).
- Kích thước bộ nhớ đệm LRU (ví dụ 200–500 đoạn gần nhất) và prompt cụ thể cho Gemini/OpenAI.
- Cơ chế fallback hiển thị thông báo nhẹ nếu một app cụ thể không trả về text node qua `AccessibilityService` (gợi ý người dùng bật chế độ OCR).
- Cách tham khảo/đối chiếu trực tiếp code pattern từ `ervareza/screen-translator` và `Tensorlong/screen-trans` khi cài đặt các module tương ứng.
