# Family Screen — Nhận tin nhắn từ điện thoại khi đang xem Ti vi

> **“Nhận tin nhắn từ điện thoại khi đang xem Ti vi”**

**Family Screen** là giải pháp nhắn tin gia đình miễn phí, giúp bố mẹ gửi lời nhắc, dặn dò hoặc hình ảnh (bài tập, lịch học, giờ đi ngủ…) từ **điện thoại qua 4G/Wi-Fi ở bất kỳ đâu** và hiển thị **toàn màn hình ngay trên TV ở nhà** — ngay cả khi con đang xem **YouTube, FPT Play** hay các ứng dụng giải trí khác.

Ứng dụng ra đời để giải quyết nhu cầu rất đời thường của nhiều gia đình: không cần gọi điện làm gián đoạn, không phải ra tận phòng khách nhắc nhở, con vẫn nhìn thấy lời nhắn rõ ràng trên màn hình TV — và bố mẹ còn biết được **con đã xem TV bao lâu** trong lần mở này, thậm chí có thể **hẹn tự động tắt TV** sau khi hết thông báo.

## Điểm nổi bật
- **Không phụ thuộc Google Play (CH Play) hay Firebase:** chạy mượt trên mọi dòng Android TV, Google TV, Android Box và đặc biệt là **TV Xiaomi bản nội địa Trung Quốc** (ví dụ `MiTV-MTEQ0`, Android 10).
- **Hiển thị toàn màn hình dễ đọc:** chữ lớn rõ từ xa, ảnh phóng to căn giữa, tự nổi bật viền vàng khi đánh dấu **Quan trọng**.
- **Đếm thời gian đã xem TV trong phiên:** ngay trên điện thoại luôn hiện rõ **Thời gian mở** (giờ:phút bắt đầu bật TV) và **Thời gian đã xem** tính đến hiện tại. Khi gửi tin, màn hình TV cũng hiện rõ dòng thời lượng ngay dưới tên người gửi (ví dụ: *Thời gian đã xem tivi lần này: 02 giờ 35 phút*), tự tính từ lúc bật TV và đặt lại khi TV nghỉ từ 2 phút trở lên.
- **Nhiều người cùng theo dõi chung 1 TV:** cả bố, mẹ (hoặc ông bà) đều kết nối song song được vào cùng 1 chiếc TV — không làm ngắt kết nối của máy đã ghép trước đó.
- **Chọn nhanh người gửi trên điện thoại:** có sẵn các nút **Bố**, **Mẹ**, **Bố mẹ** và **Tự gõ tên** — tự động ghi nhớ riêng trên từng máy cho lần gửi tiếp theo.
- **Tùy chọn "Tự động tắt tivi sau khi hết thông báo":** mặc định không tích và tự bỏ tích sau mỗi lần gửi để tránh bấm nhầm. Khi có tích, TV sẽ chờ hết giờ hiển thị rồi tự về màn hình chính để dừng YouTube/FPT Play và gửi lệnh tắt màn hình (chỉ khi thông báo tự hết giờ; bấm đóng sớm từ điện thoại thì TV không tắt).
- **Khóa trẻ em, mã PIN 4 số & nút Tắt TV (Standby) từ xa:** khóa kín màn hình TV từ điện thoại (hoặc hẹn tự khóa sau khi hết thông báo), chặn nút Home/Back/chuyển app, **tắt đi bật lại vẫn giữ nguyên màn hình khóa**. Bố mẹ mở khóa bằng 1 chạm trên điện thoại hoặc nhập **mã PIN 4 số** riêng ngay trên TV (mất Wi-Fi vẫn mở được).
- **Tự chọn thời gian hiển thị:** bố mẹ chọn trực tiếp trên điện thoại (`15 giây`, `30 giây`, `1 phút`, `3 phút`, `5 phút`), hết giờ tự tắt; không chặn nút Quay lại trên remote TV và có thể bấm **Đóng trên TV** từ xa bất cứ lúc nào.
- **Tự chạy nền & tự ẩn gọn gàng khi mới bật TV:** kết hợp kết nối thời gian thực (WebSocket) + tự kiểm tra tin mỗi 8 giây + cơ chế tự bật lại (`ServiceWatchdogReceiver`). Khi TV đã ghép nối và tự khởi chạy lúc mới bật (ví dụ qua **Clean TV**), app tự bật dịch vụ nền rồi quay về màn hình Home ngay lập tức.
- **An toàn quyền riêng tư:** dịch vụ **Trợ năng** được cấu hình tối giản — **không đọc nội dung màn hình**, chỉ hỗ trợ tắt màn hình (Standby) và chặn phím điều khiển khi bố mẹ đang bật **Khóa trẻ em**.
- **Miễn phí 0 đồng & lưu kết nối vĩnh viễn:** tắt TV qua đêm, mất điện hay cập nhật code đều **không bị mất ghép nối**.
- **Điều khiển qua Telegram (tùy chọn):** dùng menu nút bấm hoặc gửi lệnh/tin nhắn riêng để xem trạng thái TV, gửi lời nhắn, khóa/mở khóa và Standby. Cấu hình tại [docs/telegram-bot.md](docs/telegram-bot.md); tính năng web và APK hiện có được giữ nguyên.

---

## 2 chế độ dùng linh hoạt (chọn ngay trên màn hình TV)

### 1. Chế độ **Wi-Fi tại nhà (Mặc định — dễ nhất, không cần GitHub/Render/Neon!)**
Chỉ cần **cài duy nhất 1 file APK lên TV**:
1. Mở **Family Screen** trên TV → giữ nguyên tab **Wi-Fi tại nhà (Dễ nhất)**.
2. TV tự bật máy chủ mini nội bộ và hiện **mã QR + địa chỉ `http://192.168.x.x:8080` + mã 6 số**.
3. Dùng điện thoại (cùng Wi-Fi nhà) **quét mã QR**, nhập 6 số là **gửi tin, gửi ảnh, xem thời gian mở, hẹn tắt TV** dùng ngay lập tức!
- **Ưu điểm:** 0 đồng, không giới hạn dung lượng, không phải đăng ký tài khoản nào, không bao giờ chờ máy chủ ngủ.
- **Đồng bộ trải nghiệm với chế độ Render:** tự kích hoạt cơ chế canh dịch vụ (`ServiceWatchdogReceiver`) ngay sau khi ghép nối để TV không tắt ngầm máy chủ, hỗ trợ gửi tin & tải ảnh ổn định qua `http://` (hỗ trợ dữ liệu HTTP `chunked`, `Expect: 100-continue` và nén ảnh dự phòng trên trình duyệt điện thoại), tự đánh thức màn hình khi có tin mới, tự báo **TV chưa mở** trên điện thoại khi mất kết nối, và hiển thị đúng trạng thái **Wi-Fi tại nhà** (IP, mã 6 số, số máy đang nối) trong mục **Cài đặt** trên TV.
- **Lưu ý:** điện thoại cần bắt chung Wi-Fi với TV.

### 2. Chế độ **Từ xa 4G (Tùy chọn nâng cao — Render & Neon)**
Dành cho bố mẹ muốn gửi tin khi đang đi làm ngoài đường bằng 4G:
- **GitHub:** nơi cất mã nguồn và (nếu có sẵn thư mục `.github/workflows/`) tự đóng gói file cài **APK** cho TV ở mục **Actions**.
- **Render (gói Free):** "bưu điện trung gian" giúp điện thoại gửi tin qua 4G tới TV đang dùng Wi-Fi ở nhà.
- **Neon (PostgreSQL Free):** "cuốn sổ danh bạ vĩnh viễn" giúp Render nhớ mãi điện thoại nào đã kết nối với TV nào, cùng lịch sử tin nhắn và ảnh.

> **⚠️ Quan trọng khi chọn chế độ Từ xa 4G:**
> Ứng dụng **không gắn sẵn máy chủ chung**. Mỗi gia đình muốn dùng 4G từ xa **cần tự đăng ký tài khoản Render và Neon miễn phí của riêng mình** rồi dán đường link Render đó vào ứng dụng trên TV.
> - **Vì sao phải dùng riêng?** Cả Render và Neon đều miễn phí nhưng có **giới hạn dung lượng lưu trữ, băng thông và thời gian chạy mỗi tháng**. Nếu nhiều nhà dùng chung 1 máy chủ sẽ rất nhanh hết hạn mức, bị gián đoạn khi đang dùng, và dữ liệu tin nhắn/ảnh cũng nên để riêng tư cho từng nhà.
> - Nếu chỉ dùng trong nhà cùng Wi-Fi thì **không cần làm Phần 1 bên dưới** — cứ chọn **Wi-Fi tại nhà** là dùng ngay!

---

## Phần 1 *(Chỉ dành cho chế độ Từ xa 4G)*: Tự tạo kho lưu trữ (Neon) & máy chủ riêng (Render) — *0 đồng*

### Bước 1: Tạo kho dữ liệu miễn phí tại Neon
1. Truy cập **https://neon.tech** → đăng nhập miễn phí bằng Google hoặc GitHub.
2. Nếu được hỏi *What are you building with?*, chọn **Node.js** hoặc bấm **Skip**.
3. Tạo project mới: đặt tên `family-screen`, chọn **Region: Singapore**, gói **Free** → bấm **Create project**.
4. Bấm nút **Connect** trong màn hình project → copy dòng kết nối bắt đầu bằng **`postgresql://...`** *(không copy chữ `psql '` ở đầu hay dấu nháy `'` ở cuối)*.

### Bước 2: Đưa code lên GitHub & chạy trên Render
1. Đưa mã nguồn lên repository **GitHub** của bạn (file `.github/workflows/build-apk.yml` sẽ tự build APK ở mục **Actions**).
2. Vào **https://dashboard.render.com** → chọn **New +** → **Blueprint** (hoặc **Web Service**) và kết nối tới repo GitHub vừa tạo (chọn gói **Free**).
3. Sau khi dịch vụ tạo xong, vào đúng dịch vụ **`family-screen`** → chọn mục **Environment** ở cột menu bên trái *(lưu ý: tắt Google Dịch tự động trên trình duyệt để không bị dịch sai tên biến!)*.
4. Bấm **Add Environment Variable**:
   - **Key:** `DATABASE_URL`
   - **Value:** dán dòng **`postgresql://...`** vừa lấy từ Neon.
5. Bấm **Save, rebuild, and deploy** và đợi khoảng 2–3 phút tới khi hiện **Live**.

### Bước 3: Kiểm tra máy chủ đã sẵn sàng chưa
Mở link `https://<ten-dich-vu-cua-ban>.onrender.com/api/health` trên điện thoại:
- Thấy **`"ok": true`** và **`"storage": "postgres"`** là máy chủ và Neon đã kết nối vĩnh viễn thành công!

*(Tùy chọn thử nội bộ trên máy tính Windows cùng Wi-Fi không cần Render/Neon: chạy file `cloud/CHAY-MAY-CHU.bat`.)*

---

## Phần 2: Cài đặt ứng dụng trên Android TV / Android Box

### 1. Tải và cài APK
*(Nếu đã được chia sẻ sẵn file `app-debug.apk` thì chép vào USB hoặc gửi qua Bugjaeger / Send Files to TV để cài thẳng lên TV.)*

1. **Cách 1 — Tự tạo file APK từ mã nguồn bằng Android Studio** *(khuyên dùng nếu không thấy tab Actions trên GitHub)*:
   - Mở trang GitHub → bấm nút xanh **`<> Code`** → chọn **`Download ZIP`** → giải nén ra máy tính (ví dụ `Desktop\Family_Screen`).
   - Tải và cài **Android Studio** miễn phí tại **https://developer.android.com/studio** (nếu máy chưa có).
   - Mở Android Studio → chọn **`Open`** → chọn đúng thư mục vừa giải nén → đợi thanh tiến trình góc dưới phải chạy xong (*Gradle Sync*, lần đầu mất khoảng 3–10 phút để tải thư viện).
   - Vào menu **`Build`** → **`Build Bundle(s) / APK(s)`** → **`Build APK(s)`** *(bản mới có thể ghi **`Build` → `Generate App Bundles or APKs` → `Generate APKs`**)*.
   - Khi góc dưới phải hiện **`APK(s) generated successfully`**, bấm chữ **`locate`** để mở thư mục chứa file **`app\build\outputs\apk\debug\app-debug.apk`**, rồi chép vào **USB** hoặc gửi qua **Bugjaeger / Send Files to TV** để cài lên Android TV.
   - *Mẹo nhỏ:* nếu lần đầu báo thiếu SDK hoặc JDK, bấm vào dòng chữ xanh Android Studio gợi ý để tự tải bổ sung rồi **`Build`** lại.
2. **Cách 2 — Tải APK từ GitHub Actions** *(nếu repository có sẵn tab **Actions**)*:
   - Mở tab **Actions** → chọn bản build mới nhất có dấu tick xanh → tải **`family-screen-tv-apk`**, giải nén lấy file **`app-debug.apk`** và cài lên TV.

### 2. Hướng dẫn dòng lệnh ADB dành riêng cho TV Xiaomi *(đặc biệt bản nội địa Trung Quốc)*
- **Với đa số Android TV / Google TV / Android Box quốc tế** (Sony, TCL, Philips, FPT Box, Chromecast...):
  - **Không cần gõ câu lệnh nào.** Chỉ cần mở **Family Screen** → bấm **Bật cho phép ngay** → gạt bật quyền *Hiển thị trên ứng dụng khác* và bật *Trợ năng* trong Cài đặt.
- **Với TV Xiaomi bản nội địa Trung Quốc** (ví dụ `MiTV-MTEQ0`):
  - ROM Xiaomi thường ẩn nút bật quyền trong Cài đặt và **tự đưa quyền Trợ năng về `OFF` sau khi tắt/mở TV hoặc dọn RAM**.
  - Bản **Family Screen** mới đã tích hợp sẵn **cơ chế tự khôi phục Trợ năng**: chỉ cần cấp quyền `WRITE_SECURE_SETTINGS` **1 lần duy nhất qua ADB**, mỗi khi Xiaomi reset Trợ năng về `OFF`, ứng dụng sẽ **tự động bật lại**.

#### Bước chuẩn bị trên TV Xiaomi
1. Cài **bản APK Family Screen mới nhất** lên TV.
2. Vào **Cài đặt TV → Giới thiệu (About)** → bấm **OK liên tiếp 7 lần** vào mục *Số bản dựng / Build* để mở *Tùy chọn nhà phát triển*.
3. Vào **Tùy chọn nhà phát triển** → bật **Gỡ lỗi ADB (ADB Debugging)** / **Gỡ lỗi USB & Gỡ lỗi mạng**.
4. Ghi lại **địa chỉ IP Wi-Fi của TV** (có thể xem ngay trên màn hình chính ứng dụng **Family Screen** ở chế độ *Wi-Fi tại nhà*, ví dụ `192.168.1.25`).

#### Cách A — Chạy từ máy tính bằng ADB *(khuyên dùng, chỉ cần làm 1 lần)*
Mở **Command Prompt / PowerShell** (Windows) hoặc **Terminal** (macOS/Linux), thay `<IP_TIVI>` bằng IP thật của TV rồi chạy lần lượt:

```bash
adb connect <IP_TIVI>:5555
adb shell pm grant com.aistudio.familyscreen.tvkxmz android.permission.WRITE_SECURE_SETTINGS
adb shell appops set com.aistudio.familyscreen.tvkxmz SYSTEM_ALERT_WINDOW allow
adb shell dumpsys deviceidle whitelist +com.aistudio.familyscreen.tvkxmz
adb shell appops set com.aistudio.familyscreen.tvkxmz RUN_IN_BACKGROUND allow
adb shell appops set com.aistudio.familyscreen.tvkxmz RUN_ANY_IN_BACKGROUND allow
adb shell settings put secure enabled_accessibility_services com.aistudio.familyscreen.tvkxmz/com.example.service.TvPowerAccessibilityService
adb shell settings put secure accessibility_enabled 1
```

> **Lưu ý quan trọng khi chạy lệnh:**
> - Khi chạy dòng `adb connect <IP_TIVI>:5555` lần đầu, nhìn lên màn hình TV và bấm **Cho phép (Allow)** *(có thể tích "Luôn cho phép từ máy tính này")*.
> - **Nếu TV đang bật sẵn dịch vụ Trợ năng khác** (ví dụ *Clean TV*): hãy chạy trước `adb shell settings get secure enabled_accessibility_services` để lấy danh sách hiện có, rồi **nối thêm** bằng dấu `:` thay vì ghi đè:
>   ```bash
>   adb shell settings put secure enabled_accessibility_services "<DICH_VU_CU>:com.aistudio.familyscreen.tvkxmz/com.example.service.TvPowerAccessibilityService"
>   ```
> - Sau khi cấp quyền thành công, mở **Family Screen → Cài đặt** trên TV sẽ thấy dòng xác nhận: ***Tự khôi phục Trợ năng khi TV Xiaomi reset: Đã cấp quyền (ADB).***

#### Cách B — Chạy từ điện thoại Android bằng Bugjaeger *(nếu không có máy tính)*
1. Cài **Bugjaeger** trên điện thoại Android (cùng Wi-Fi với TV) và kết nối tới `<IP_TIVI>:5555`.
2. Mở tab gõ lệnh trên Bugjaeger, dán và gửi **từng dòng một** *(không có tiền tố `adb shell ` và không dán kèm chữ `baymax:/ $`)*:
   ```text
   pm grant com.aistudio.familyscreen.tvkxmz android.permission.WRITE_SECURE_SETTINGS
   ```
   ```text
   cmd appops set com.aistudio.familyscreen.tvkxmz SYSTEM_ALERT_WINDOW allow
   ```
   ```text
   dumpsys deviceidle whitelist +com.aistudio.familyscreen.tvkxmz
   ```
   ```text
   cmd appops set com.aistudio.familyscreen.tvkxmz RUN_IN_BACKGROUND allow
   ```
   ```text
   cmd appops set com.aistudio.familyscreen.tvkxmz RUN_ANY_IN_BACKGROUND allow
   ```
   ```text
   cmd appops set com.aistudio.familyscreen.tvkxmz WAKE_LOCK allow
   ```
   ```text
   settings put secure enabled_accessibility_services com.aistudio.familyscreen.tvkxmz/com.example.service.TvPowerAccessibilityService
   ```
   ```text
   settings put secure accessibility_enabled 1
   ```

#### Lệnh kiểm tra nhanh khi cần gỡ lỗi trên TV Xiaomi
- **Kiểm tra trạng thái các quyền AppOps:**
  ```bash
  adb shell cmd appops get com.aistudio.familyscreen.tvkxmz
  ```
- **Kiểm tra danh sách dịch vụ Trợ năng đang bật:**
  ```bash
  adb shell settings get secure enabled_accessibility_services
  ```
- **Kiểm tra dịch vụ chạy nền có đang sống không** *(khi đang mở YouTube)*:
  ```bash
  adb shell dumpsys activity services com.aistudio.familyscreen.tvkxmz
  ```
- **Kiểm tra đã cấp quyền `WRITE_SECURE_SETTINGS` chưa:**
  ```bash
  adb shell dumpsys package com.aistudio.familyscreen.tvkxmz | grep WRITE_SECURE_SETTINGS
  ```

*(Nếu dùng Bugjaeger thì bỏ chữ `adb shell ` ở đầu mỗi dòng kiểm tra.)*

### 3. Ghi chú khi bật quyền tắt màn hình (Standby) & khóa phím điều khiển
- Mở **Family Screen** trên TV → **Cài đặt** → bấm **Mở cài đặt Trợ năng** → bật **Family Screen** (hoặc dùng dòng lệnh ADB ở mục 2 trên TV Xiaomi).
- Sau khi bật Trợ năng:
  - Chức năng **Tắt màn hình (Standby)** có thể tắt đen màn hình TV (tự dùng lớp phủ đen dự phòng trên dòng TV Xiaomi không hỗ trợ lệnh khóa hệ thống).
  - Khi bật **Khóa trẻ em**, toàn bộ phím điều khiển từ xa (**Home, Back, Menu, Settings, Voice, phím ứng dụng, âm lượng…**) đều bị chặn cho tới khi mở khóa bằng điện thoại hoặc nhập đúng **mã PIN 4 số** (phím nguồn vẫn hoạt động bình thường).

Xem thêm danh sách kiểm tra chi tiết cho TV Xiaomi tại `docs/xiaomi-tv-checklist.md`.

---

## Phần 3: Ghép nối & sử dụng hằng ngày

1. **Chọn chế độ trên TV (mở Family Screen):**
   - **Cách 1 — Wi-Fi tại nhà *(Khuyên dùng, dễ nhất)*:** giữ nguyên tab **Wi-Fi tại nhà (Dễ nhất)** — màn hình TV tự hiện **mã QR + địa chỉ `http://192.168.x.x:8080` + mã 6 số** (không cần GitHub, Render hay Neon).
   - **Cách 2 — Từ xa 4G *(Render & Neon)*:** chuyển sang tab **Từ xa 4G (Render)** → dán **đường link Render riêng của gia đình bạn** (`https://<ten-dich-vu-cua-ban>.onrender.com`, ô mặc định để trống) → bấm **Lấy mã 6 số** để hiện mã 6 số kèm mã QR.
2. **Trên điện thoại bố mẹ:** quét mã QR hiện trên TV (hoặc mở địa chỉ Wi-Fi / link Render bằng trình duyệt) → nhập tên người gửi + mã 6 số → bấm **Kết nối với tivi**. *(Có thể chọn "Thêm vào màn hình chính" để dùng như một app thật.)*
3. **Gửi tin:** chọn người gửi (**Bố / Mẹ / Bố mẹ / Tự gõ tên**), gõ lời nhắn (hoặc chọn câu nhắc nhanh), có thể chụp/chọn ảnh, chọn thời gian hiển thị (**15 giây / 30 giây / 1 phút / 3 phút / 5 phút**), tích **Quan trọng** nếu muốn viền vàng nổi bật, tích **Tự động tắt tivi** hoặc **Khóa màn hình TV sau khi hết thông báo** khi muốn hẹn giờ → bấm **Gửi lên tivi**.
4. **Quản lý & kiểm tra nhanh:**
   - Ngay phía trên khung gửi tin trên điện thoại luôn hiển thị **Thời gian mở** (giờ:phút TV bắt đầu phiên xem) và **Thời gian đã xem** tính đến hiện tại.
   - Trong mục **Tin đã gửi gần đây** trên điện thoại, bạn có thể bấm **Đóng trên TV** từ xa, bấm **Xóa** từng tin hoặc **Xóa tất cả** (có hỏi xác nhận trước khi xóa).
   - Link `.../api/health`: thấy `"onlineTvs": 1` là TV đang bật & trực tuyến; `"0"` là TV đang tắt/ngủ (tin đã gửi sẽ tự hiện khi TV bật lại).

### Dùng chung cho cả Bố và Mẹ (nhiều điện thoại cùng theo dõi 1 TV)
- **Cách thêm điện thoại thứ 2:**
  - *Chế độ Wi-Fi tại nhà:* lấy điện thoại thứ 2 quét lại đúng **mã QR** đang hiện trên TV và nhập **mã 6 số**.
  - *Chế độ Từ xa 4G:* mở **Family Screen** trên TV → bấm **Lấy mã 6 số** mới → mở link Render trên điện thoại thứ 2 (hoặc quét mã QR) rồi nhập mã mới đó. Máy thứ nhất **vẫn giữ kết nối bình thường**.
- **Theo dõi đồng bộ:** Cả hai máy đều thấy chung trạng thái **TV đang mở**, **Thời gian mở**, **Thời gian đã xem**, và cùng xem được danh sách **Tin đã gửi gần đây** (ghi rõ người gửi là *Bố* hay *Mẹ*).
- **Tự nhớ tên riêng từng máy:** Điện thoại bố chọn sẵn **Bố**, điện thoại mẹ chọn sẵn **Mẹ** — mỗi máy tự lưu lựa chọn riêng trên trình duyệt của mình.
- **Lưu ý nhỏ:** Nút **Xóa / Xóa tất cả** và **Đóng trên TV** sẽ áp dụng chung cho danh sách của chiếc TV đó trên cả hai máy.

---

## Phần 4: Khóa trẻ em, Tắt TV (Standby) từ xa & Cài đặt mã PIN 4 số

Tính năng này hoạt động trên cả **Wi-Fi tại nhà** lẫn **Từ xa 4G**, giúp bố mẹ kiểm soát giờ xem tivi an toàn mà không lo trẻ tự mở lại.

### 1. Cài đặt & đổi mã PIN 4 số của bố mẹ
Ứng dụng **không đặt sẵn mã mặc định dễ đoán** (như `0000` hay `1234`) để tránh trẻ em bấm mò được. Sau khi cài bản mới, bố mẹ tự đặt mã riêng theo 1 trong 2 cách:
- **Cách 1 — Đặt ngay trên điện thoại (nhanh nhất):**
  1. Mở giao diện gửi tin trên điện thoại → tìm thẻ **Khóa trẻ em & Điều khiển TV**.
  2. Bấm **Đặt mã PIN** (hoặc **Đổi mã PIN** nếu đã có).
  3. Nhập **4 chữ số** riêng của bố mẹ → bấm **Lưu mã**.
- **Cách 2 — Đặt trực tiếp trên TV:**
  1. Mở **Family Screen** trên TV → vào tab **Cài đặt**.
  2. Ở mục **Khóa trẻ em & Mã PIN 4 số**, bấm **Đặt mã PIN 4 số** (hoặc **Đổi mã PIN 4 số**).
  3. Nhập mã mới 2 lần để xác nhận → bấm **Lưu mã PIN**.
  4. *(Có thể bấm nút **Thử khóa** ngay bên cạnh để kiểm tra màn hình khóa trước khi dùng thật.)*

> **Bảo mật & chống bấm mò:**
> - Nếu nghi bị con nhìn thấy hoặc phát hiện mã, bố mẹ chỉ cần bấm **Đổi mã PIN** ngay trên điện thoại (mã cũ lập tức hết hiệu lực; quên mã trên TV cũng có thể đặt lại từ điện thoại đã ghép nối).
> - Mã PIN luôn được lưu dưới dạng **đã mã hóa**, không hiện số thô trên màn hình hay trong cơ sở dữ liệu.
> - Nếu nhập sai **5 lần liên tiếp** trên TV, bàn phím sẽ tự **tạm nghỉ 30 giây** rồi mới cho nhập tiếp.

### 2. Các nút điều khiển trong thẻ “Khóa trẻ em & Điều khiển TV” trên điện thoại
Ngay phía dưới khung thời gian đã xem trên điện thoại có nhãn trạng thái (**Đang mở** / **Đang khóa**) và 4 nút bấm nhanh:
- **Khóa TV ngay:** dừng ứng dụng đang phát (YouTube, FPT Play…), phủ kín màn hình TV bằng **màn hình khóa đen** kèm ổ khóa và bàn phím mã PIN 4 số.
- **Mở khóa TV:** mở lại TV ngay lập tức từ xa bằng 1 chạm (dù TV đang ở trong nhà hay ngoài đường qua 4G).
- **Khóa + Tắt TV:** vừa **khóa trẻ em** vừa đưa TV vào chế độ ngủ (**Standby**) cho tiết kiệm điện. Nếu trẻ lén bấm nút nguồn trên remote bật TV lên, **màn hình khóa vẫn hiện ngay** và đòi mã PIN 4 số (hoặc mở từ điện thoại).
- **Tắt TV (Standby):** chỉ tắt màn hình / dừng ứng dụng đang phát mà **không khóa** — lần sau bật lên xem lại bình thường.

*(Ngoài ra, trong khung gửi tin nhắn còn có ô tích **“Khóa màn hình TV sau khi hết thông báo”** — mặc định không tích và tự bỏ tích sau mỗi lần gửi. Có thể tích đồng thời với **“Tự động tắt tivi”** để hết giờ thông báo TV tự khóa và tắt màn hình.)*

### 3. Hai cách mở khóa an toàn (không lo mất Wi-Fi bị khóa luôn TV)
- **Mở từ xa bằng điện thoại:** bấm **Mở khóa TV** (dùng qua Wi-Fi tại nhà hoặc 4G).
- **Mở trực tiếp bằng điều khiển TV:** trên màn hình khóa, dùng phím mũi tên/OK (hoặc phím số trên remote) nhập đúng **mã PIN 4 số** của bố mẹ. Cách này **không cần mạng Wi-Fi** vẫn mở được bình thường.

### 4. Lưu ý nhỏ khi sử dụng tính năng khóa & Standby
- **Về nút Tắt màn hình (Standby):** cần bật quyền **Trợ năng** cho **Family Screen** (xem mục 3 ở **Phần 2**) để TV tắt đen màn hình hẳn. Nếu chưa bật Trợ năng, TV vẫn tự quay về màn hình chính để ngắt phim/âm thanh và vẫn giữ chặt màn hình khóa.
- **Khi tắt nguồn hoặc rút điện bật lại:** trạng thái *đang khóa* được lưu cứng trong TV. Khi bật lại (hoặc qua trình tự chạy nền như **Clean TV**), app sẽ **tự bật lại màn hình khóa ngay**, không tự ẩn về màn hình chính như lúc bình thường.
- **Phạm vi khóa trẻ em:** khóa phần mềm này chặn kín mọi thao tác hằng ngày của trẻ nhỏ (bấm **Home**, **Back**, chuyển ứng dụng, tắt/bật nguồn). Chỉ trường hợp người lớn am hiểu kỹ thuật dùng máy tính/khôi phục cài đặt gốc để gỡ ứng dụng thì không app thông thường nào trên Android TV chặn được nếu không reset gốc máy.
- **Cập nhật khi dùng chế độ Từ xa 4G:** **không cần chỉnh sửa gì ở Neon hay Render** — chỉ cần đẩy mã nguồn mới lên GitHub là Render tự cập nhật, toàn bộ trạng thái khóa và mã PIN đã mã hóa tự động lưu chung trong dữ liệu hiện có của Neon.


## Phần 5: Điều khiển TV bằng Telegram Direct

Telegram Direct là kênh điều khiển bổ sung: TV nhận lệnh văn bản trực tiếp từ nhóm Telegram gia đình. Kênh này hoạt động độc lập với Render khi TV có Internet; Wi-Fi nội bộ và Render vẫn được giữ nguyên.

### 1. Phân biệt Telegram Bot (Render) và Telegram Direct

- **Telegram Bot / Render Server:** dùng menu nút bấm của Bot; lệnh được xử lý qua máy chủ Render.
- **Telegram Direct:** gửi câu lệnh văn bản vào **nhóm Telegram gia đình**; TV nhận trực tiếp qua phiên Telegram đã đăng nhập trên TV.
- Chọn **Telegram Direct** trong mục **Chế độ điều khiển** của Bot chỉ chuyển hướng dẫn sử dụng Bot cho tài khoản Telegram đó. Đây không phải công tắc bật Direct trên TV và không làm TV phải chuyển khỏi Wi-Fi hay Render.
- Muốn Direct hoạt động, TV vẫn phải được cài APK có tính năng Direct, đăng nhập Telegram và bật dịch vụ Direct.

### 2. Chuẩn bị thông tin

Cần chuẩn bị:

1. **API ID** và **API Hash** của ứng dụng Telegram.
2. **Group ID** dạng số của nhóm gia đình (thường là số âm).
3. **Telegram User ID** dạng số của từng thành viên được phép điều khiển.
4. Tài khoản Telegram gia đình có mặt trong nhóm.

API ID/API Hash là thông tin cấu hình ứng dụng, không thay thế việc xác thực tài khoản. Không gửi mã đăng nhập, mật khẩu xác minh hai bước hoặc API Hash vào nhóm chat.

**Lưu ý:** Telegram Direct trên TV tạo phiên đăng nhập riêng. Không sao chép file phiên `telegram.session` từ Smart Học Tập sang TV; việc đăng nhập TV không thay thế hay đăng xuất phiên Telegram trên thiết bị khác.

### 3. Cấu hình trên TV

1. Cài/cập nhật APK Family Screen có hỗ trợ Telegram Direct.
2. Mở Family Screen trên TV, vào phần cài đặt Telegram Direct.
3. Nhập API ID và API Hash.
4. Đăng nhập bằng số điện thoại Telegram của tài khoản gia đình; nhập mã xác minh Telegram gửi đến và mật khẩu xác minh hai bước nếu tài khoản yêu cầu.
5. Nhập Group ID của nhóm gia đình.
6. Nhập các Telegram User ID được phép điều khiển. Nếu có nhiều thành viên, nhập các ID phân tách bằng dấu phẩy.
7. Bật Telegram Direct và kiểm tra trạng thái kết nối.

Tên gọi/vị trí từng mục có thể thay đổi theo phiên bản APK. Chỉ cấu hình nhóm gia đình và những thành viên thực sự cần quyền điều khiển.

### 4. Câu lệnh tiếng Việt trong nhóm

Giả sử tên TV đang đặt trong Family Screen là **Phòng khách**. Gửi các câu sau trực tiếp vào nhóm gia đình:

| Tác vụ | Lệnh gửi trong nhóm |
|---|---|
| Xem trạng thái TV | `Phòng khách trạng thái` |
| Khóa TV | `Phòng khách khóa` |
| Mở khóa TV | `Phòng khách mở khóa` |
| Gửi tin nhắn lên TV | `Phòng khách nhắn Đến giờ học rồi nhé` |
| Đóng thông báo đang hiển thị | `Phòng khách đóng thông báo` |
| Đổi tên TV | `Phòng khách đổi tên TV phòng học` |

Có thể dùng chữ hoa/thường và bỏ dấu trong cụm lệnh, ví dụ `Phong khach trang thai`. Để tránh nhầm TV, nên giữ tên TV đúng như tên đang hiển thị trong ứng dụng.

Sau khi đổi tên thành **TV phòng học**, hãy dùng tên mới ở các lệnh tiếp theo:

- `TV phòng học trạng thái`
- `TV phòng học nhắn Nhớ chuẩn bị sách nhé`

Tên mới phải dài từ 1 đến 60 ký tự. Nếu điều khiển nhiều TV trong cùng một nhóm, hãy đặt tên riêng, không trùng nhau.

Cú pháp cũ theo Device ID vẫn được hỗ trợ cho các tác vụ cơ bản:

- `/fs status TV-XXXXXXXX`
- `/fs message TV-XXXXXXXX Nội dung tin nhắn`
- `/fs lock TV-XXXXXXXX`
- `/fs unlock TV-XXXXXXXX`
- `/fs dismiss TV-XXXXXXXX`

Thay `TV-XXXXXXXX` bằng Device ID thực tế của TV. Cú pháp cũ không có lệnh đổi tên; hãy dùng cú pháp tiếng Việt theo tên TV để đổi tên.

### 5. Đổi tên TV và đồng bộ lên Render

Ví dụ gửi: `Phòng khách đổi tên TV phòng học`.

- TV đổi tên cục bộ ngay sau khi nhận lệnh hợp lệ.
- Nếu TV đã ghép nối Render, có Device Token hợp lệ và đang dùng kết nối Cloud/Render, ứng dụng sẽ gửi tên mới lên máy chủ qua API đổi tên thiết bị.
- Nếu gửi lên Render chưa thành công, ứng dụng lưu trạng thái chờ và thử đồng bộ lại định kỳ khi điều kiện kết nối Cloud/Render đáp ứng.
- Nếu TV chưa ghép nối Render hoặc chỉ đang dùng Wi-Fi nội bộ, tên vẫn đổi trên TV nhưng chưa thể cập nhật lên danh sách thiết bị trên web/mobile qua Render. Hãy kết nối lại chế độ Cloud/Render để đồng bộ.

Telegram Direct vẫn nhận lệnh trực tiếp khi Render gặp sự cố, miễn TV còn Internet và phiên Telegram Direct hoạt động.

### 6. Chọn chế độ trong Telegram Bot

1. Gửi `/start` hoặc `/menu` cho Bot để mở menu.
2. Vào **Cài đặt → Chế độ điều khiển**.
3. Chọn **Render Server** nếu muốn dùng menu/nút bấm của Bot qua Render.
4. Chọn **Telegram Direct** nếu muốn dùng câu lệnh văn bản trong nhóm gia đình. Bot sẽ hiển thị hướng dẫn cú pháp và TV đang được chọn.

Việc chọn chế độ là lựa chọn theo tài khoản Telegram khi dùng Bot; nó không tự đăng nhập Direct trên TV, không tắt Wi-Fi và không xóa cấu hình Render.

### 7. Bảo mật và khắc phục sự cố

- TV chỉ xử lý lệnh từ đúng Group ID và User ID đã cho phép, đồng thời lệnh phải nhắm đúng TV.
- Lệnh chuyển tiếp, tin nhắn đã chỉnh sửa, tin quá hạn, tin nhắn trùng lặp hoặc sai cú pháp sẽ bị từ chối. Lệnh hiện có giới hạn tuổi tối đa 120 giây và độ lệch thời gian tương lai tối đa 30 giây.
- Nếu TV không phản hồi, kiểm tra Internet, trạng thái đăng nhập Direct, Group ID, danh sách User ID, tên TV và việc gửi lệnh đúng nhóm.
- Nếu một thành viên không điều khiển được TV, kiểm tra User ID dạng số của chính tài khoản gửi lệnh đã được thêm vào danh sách cho phép trên TV chưa.
- Nếu lệnh đổi tên thành công trên TV nhưng tên trên web/mobile chưa đổi, kiểm tra TV đã ghép nối Render và đang có kết nối Cloud/Render hay chưa.
- Nếu có nhiều TV, mỗi TV phải được cấu hình đúng nhóm, quyền thành viên và tên riêng; câu lệnh phải bắt đầu bằng tên của TV đích.


---

## Lưu ý nhỏ khi sử dụng lâu dài
- **Render gói Free** sẽ tự tạm ngủ nếu TV tắt lâu không có truy cập; lần đầu mở lại mất khoảng **30–50 giây** để thức dậy, nhưng nhờ **Neon** nên **không bao giờ mất ghép nối** hay tin nhắn/ảnh.
- **Khi TV Xiaomi rút hẳn điện qua đêm:** một số bản ROM Xiaomi nội địa chặn ứng dụng tự chạy sau khi cắm lại điện. Nếu dùng trình khởi chạy hỗ trợ tự mở app khi bật TV (ví dụ **Clean TV**), hãy chọn **Family Screen** làm app tự khởi chạy — ứng dụng sẽ âm thầm kích hoạt kết nối nền rồi tự ẩn về màn hình Home để con chọn app xem bình thường mà **không cần nhập lại mã 6 số**.
- **Khi đồng bộ bản mới lên GitHub:** chỉ cần đẩy mã nguồn mới lên GitHub để **Render** tự cập nhật giao diện điện thoại & máy chủ; **Neon** không cần thao tác lại gì cả.
- **Khi cài đè bản APK mới:** nếu chữ ký APK thay đổi khiến TV không cho cài đè, hãy gỡ bản cũ, cài bản mới rồi chạy lại các lệnh Bugjaeger ở Phần 2 (nếu cần). Khi đã dùng ổn định thì không cần đụng tới Bugjaeger nữa.
