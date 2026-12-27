# Changelog - LegendaryPlugin Add-on

## Unreleased (AntiESP backend và packet diagnostics)
- Sửa BlockGuardListener: break/place/explosion/piston chỉ cập nhật tracking ở MONITOR và bỏ qua event đã bị hủy; thêm unit test tái hiện lỗi tracked chest bị xóa sai.
- Thêm adapter tùy chọn cho Raytrace public API (không copy/shade source): xác minh engine, kiểm tra world/block/entity visibility và reset sau teleport/world change.
- Trong world Raytrace bảo vệ, ContainerGuard fallback không còn gửi block giả chồng lên packet output của engine; world khác vẫn dùng fallback cũ.
- Thêm adapter PacketEvents 2.15.1+ ở read-only MONITOR để đếm nhóm packet outbound theo UUID (chunk, block update, block entity, entity spawn/state, sound/particle/event); không sửa/cancel packet.
- Thêm lệnh /legendary antiesp và /legendary packets <player> cho staff; bộ đếm xóa khi player disconnect.
- Khai báo Raytrace và PacketEvents là optional server dependencies/load-before; không đóng gói hai plugin GPL-3.0-only vào LegendaryPaper.
- Chưa xong: own PacketEvents masking backend, AntiESP packet-level tests cho tất cả biến thể chunk/NBT/entity/effects và benchmark 100 players.

## Unreleased (mở rộng tương thích Paper 1.21.4+)
- Hạ API baseline từ Paper 26.3 xuống **Paper 1.21.4**; `api-version: '1.21.4'` để server 1.21.4 không từ chối plugin.
- Hạ bytecode mục tiêu xuống **Java 21**; tương thích runtime Java 25 trên Paper 26.1+.
- CI kiểm tra Paper 1.21.4/JDK 21 và Paper 26.3 stable/JDK 25; Paper 26.4.1 beta là job preview riêng, không chặn build stable.
- Định hướng AntiESP: PacketEvents 2.15.0+ cho interception, Paper Anti-Xray cho quặng, engine visibility/ray tracing riêng. Chưa thêm dependency hoặc tuyên bố module AntiESP đã hoàn thành.

## 4.0.0 (nâng lên Minecraft/Paper 26.3, giao thức v4, Verification Gate)
- Nền tảng: Paper 26.3, Java 25, `api-version '26.3'`; lệnh đăng ký bằng Brigadier qua `LifecycleEvents.COMMANDS`
  (bỏ thao tác CommandMap); chỉ dùng scheduler của Paper (`getAsyncScheduler`, `Player#getScheduler`).
- Giao thức **v4** (không tương thích v3): challenge 159 byte có `keyId`/`maxChunks`, AAD ràng buộc phiên bản +
  keyId + challengeId + chỉ số chunk, `VERSION_MISMATCH` rõ ràng, khóa phiên dẫn xuất một lần mỗi vòng, giới hạn
  tổng ciphertext 393.216 byte, zlib không được thừa byte.
- Khóa server theo `keyId`: `keys/server_<id>_private.key|_public.key`, tự di chuyển khóa v3 (`*.v3.bak`),
  ghi nguyên tử, từ chối cặp khóa thiếu/lệch/hỏng. `handshake.key-id` (mặc định 1). `exportkey` in `keyId:base64`.
- **Verification Gate** (PENDING -> VERIFIED), mặc định bật, đóng khi lỗi, có `revert-on-heartbeat-failure`
  và thông điệp `messages.verification-pending`; ContainerGuard không lộ rương thật cho người bị hạn chế.
- `ReportAssembler` tách riêng, kiểm tra không đổi trạng thái khi gói bị từ chối; giải mã nặng chạy bất đồng bộ
  và bỏ kết quả cũ nếu vòng đã đổi.
- `ConfigMigrator` (config-version 2): sao lưu, bổ sung khóa thiếu, cập nhật thông điệp kick cũ.
- Bộ test thuần JDK (35 kiểm tra) + cầu nối JUnit 5 + vector chuẩn dùng chung với mod.
- Không đổi: allowlist, cảnh báo staff, nhịp tim, ContainerGuard (piston/catch-up).
- Chưa làm theo quyết định: Folia (để sau).

## 3.0.0 (đổi tên + viết lại lớp giao thức theo RFC "Enterprise Security Edition")
- Đổi tên ModGuard -> LegendaryPluginAddon (`com.legendary.addon`, `/legendary`, quyền `legendary.addon.*`).
- Giao thức v3: server có danh tính Ed25519 tự sinh/lưu; mỗi challenge ký bằng Ed25519, kèm khóa X25519 tạm thời.
- Giải mã từng chunk AES-256-GCM (khóa HKDF-SHA256), ghép, giải nén có giới hạn chống zip bomb.
- Bỏ mục `secret` trong `config.yml` và toàn bộ logic kiểm tra secret.
- Thêm `/legendary exportkey`; thêm alias `lg`, `laddon`, `modguard`.
- Sửa lỗi bảo mật: bản nháp hủy bộ đếm giờ kick trước khi kiểm tra nội dung báo cáo. Nay chỉ hủy sau khi xác minh.
- Sửa lỗi layering: plugin không còn import code của mod.
- Giữ nguyên: ContainerGuard (kể cả piston/catch-up), allowlist, nhịp tim.
