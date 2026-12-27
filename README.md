# LegendaryPlugin Add-on (Paper 26.3) v4.0.0

Plugin Paper xác thực client **LegendaryMod**, đối chiếu allowlist, cảnh báo staff, chặn người chơi chưa
xác minh tương tác với thế giới (Verification Gate), và giấu rương/thùng khỏi hack xem bản đồ từ xa
(ContainerGuard). Giao thức mạng: **v4** (không tương thích v3; mod và plugin phải cùng bản 4.0.0).

## Yêu cầu
- Server **Paper 26.3** (không dùng NMS/reflection, chỉ API Paper), **Java 25**.
- Build bằng Maven + JDK 25. Chỉ dùng API công khai.

## Build và kiểm thử
    mvn -B clean verify
`verify` chạy bộ test thuần JDK (mã hóa, giao thức, keystore, gate, vector chuẩn `protocol-vectors-v4.json`).
File: `target/LegendaryPluginAddon-4.0.0.jar` -> thư mục `plugins/`.
`paper-api` đang khai báo theo dải phiên bản `[26.3.build,)` trong `pom.xml`: nếu Maven không phân giải được,
mở https://docs.papermc.io/paper/dev/getting-started/paper-plugins/ và `repo.papermc.io` để lấy số build 26.3
mới nhất rồi ghim cứng vào `pom.xml`.

## Cài đặt
1. Chạy server một lần: plugin tự sinh `plugins/LegendaryPluginAddon/keys/server_1_private.key` và
   `server_1_public.key` (số `1` = `handshake.key-id`). **Không bao giờ chia sẻ file private.**
   Nếu có khóa v3 cũ (`server_private.key`/`server_public.key`), plugin tự chuyển thành `server_1_*` và đổi
   tên bản cũ thành `*.v3.bak` (chỉ cho keyId 1).
2. `legendary exportkey` (console hoặc admin) in đúng **một dòng** dạng `keyId:base64`. Dán nguyên dòng vào
   `legendary-trustanchor.txt` của mod rồi build mod.
3. Chạy lệnh bước build mod in ra: `legendary allow legendarymod <sha256>` để khóa hash mod (bắt buộc).
4. Cho tài khoản staff tin cậy vào với bộ mod chuẩn, rồi `legendary allowall <tên>` cho các mod còn lại.
5. Khi thử nghiệm đặt `handshake.kick-if-missing-mod: false` (và cân nhắc `verification-gate.enabled`).

Xoay khóa: tạo khóa mới bằng cách đổi `handshake.key-id` (ví dụ 2), khởi động lại, thêm dòng `2:...` vào Trust
Anchor của mod (giữ dòng `1:` cho tới khi mọi người chơi đã cập nhật), sau đó mới thêm `revoked:1`.

## Verification Gate (mới)
Mỗi người chơi vào trạng thái **PENDING** cho tới khi nộp một báo cáo hợp lệ (đã giải mã, giải nén, phân
tích được) -> **VERIFIED**. Khi còn PENDING, plugin hủy: tương tác khối/thực thể, mở kho, đặt/phá khối, vứt/nhặt
đồ. Người có quyền `legendary.addon.bypass.handshake` được miễn (tính động, đổi quyền có hiệu lực ngay).
Lỗi bất ngờ trong gate luôn **đóng** (hạn chế người chơi, không mở). Cấu hình:

    verification-gate:
      enabled: true
      revert-on-heartbeat-failure: false   # true: nhịp tim thất bại -> thử lại tối đa 3 lần rồi trả về PENDING
      message-cooldown-seconds: 3

Gate xét theo "đã nộp báo cáo hợp lệ", **không** theo allowlist (mod lạ chỉ báo staff). ContainerGuard không
tiết lộ rương thật cho người chơi đang bị hạn chế.

## Lệnh (`/legendary`, alias `/lg`, `/laddon`, `/modguard`) - quyền `legendary.addon.admin`
`reload`, `info <người>` (hiện PENDING/VERIFIED), `allow <modid> <sha256|*>`, `disallow <modid> [sha256|*]`,
`allowall <người>`, `list [modid]`, `guard-status`, `exportkey`. Lệnh dùng Brigadier (có gợi ý tab).
Đổi `handshake.key-id` cần **khởi động lại**; `reload` chỉ cảnh báo.

## Quyền
`legendary.addon.admin`, `legendary.addon.notify` (mặc định OP), `legendary.addon.bypass.handshake`
(không ai; cho người chơi Bedrock/Geyser), `legendary.addon.bypass.containerguard` (mặc định OP).

## Giao thức v4 (tóm tắt, bản đầy đủ: `PROTOCOL-CONTRACT.md` trong gói tài liệu SDD)
Challenge 159 byte ký Ed25519 (+ khóa X25519 tạm), báo cáo chia chunk AES-256-GCM với khóa HKDF-SHA256 và AAD
ràng buộc phiên bản/keyId/challengeId/chỉ số. Giới hạn: tối đa 16 chunk, 393.216 byte mã hóa, giải nén <= 2 MiB
và tỷ lệ 20:1, zlib không được thừa byte, <= 4096 mục, challenge tối đa 30 giây tuổi. Chỉ hủy bộ đếm giờ kick
SAU KHI báo cáo giải mã + giải nén + phân tích thành công. Gói sai phiên bản được báo `VERSION_MISMATCH`.

## Cấu hình
`config.yml` có `config-version: 2`. Khi nâng cấp từ bản cũ, plugin sao lưu `config.yml.bak-v<N>`, bổ sung khóa
còn thiếu (kèm chú thích) và thay thông điệp kick mặc định cũ nhắc "Fabric 1.20.4". Ghi file lỗi thì không làm
plugin dừng.

## Giới hạn cần biết
- Client không được xác thực bằng mật mã: một chương trình tự viết vẫn nộp được báo cáo "sạch" đúng định dạng.
  Đây là giới hạn bản chất. Gate chỉ buộc **có** một báo cáo hợp lệ, không chứng minh client trung thực.
- Gate hủy sự kiện ở mức `HIGHEST`; plugin khác chạy sau (`MONITOR` không hủy được) hoặc bật lại sự kiện đã hủy
  bằng `ignoreCancelled=false` ở mức cao hơn có thể vô hiệu hóa nó. Gate không chặn lệnh và chat.
- OP / người có quyền bypass nhìn thấy rương thật (ContainerGuard cũng bypass cho `...bypass.containerguard`).
- **Folia chưa được bật** (`folia-supported` không có trong `paper-plugin.yml`); ContainerGuard chưa viết lại
  theo region. Làm ở đợt sau theo yêu cầu.
- Quyền file khóa private (`600`) chỉ áp dụng trên hệ POSIX; trên Windows hãy tự giới hạn quyền thư mục `keys/`.

## Chưa kiểm chứng (cần build thật để xác nhận)
Phần logic thuần JDK đã được test (35 kiểm tra). Các lớp dùng API Paper chưa được biên dịch trong môi trường
soạn thảo: `LifecycleEvents.COMMANDS` + `registrar().register(node, description, aliases)`,
`Player#getScheduler().run`, `Bukkit.getAsyncScheduler().runNow`, `getComponentLogger`, API chú thích của
`YamlConfiguration` (`setComments`/`getComments`/`setInlineComments`), `JavaPlugin#getTextResource`, và dải phiên
bản `paper-api`. Nếu `mvn -B clean verify` báo lỗi, dán log để sửa.
