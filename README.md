# LegendaryPlugin Add-on (Paper 1.21.4+) v4.0.0

Plugin Paper xác thực client **LegendaryMod**, đối chiếu allowlist, cảnh báo staff, chặn người chơi chưa
xác minh tương tác với thế giới (Verification Gate), và giấu rương/thùng khỏi hack xem bản đồ từ xa
(ContainerGuard). Giao thức mạng: **v4** (không tương thích v3; mod và plugin phải cùng bản 4.0.0).

## Nền tảng và phiên bản hỗ trợ

- **Phiên bản tối thiểu:** Paper **1.21.4**.
- **Dòng stable đã đưa vào CI:** Paper **1.21.4 → 26.3** (26.3 là dòng stable mới nhất đã xác minh tại thời điểm cập nhật).
- **Preview:** Paper **26.4.1** được kiểm tra riêng trên CI; hiện là nhánh preview/beta, chưa phải cam kết tương thích stable.
- **Java:** bytecode phát hành là Java 21. Dùng Java 21 cho Paper 1.21.4–1.21.11; Paper 26.1+ yêu cầu Java 25 khi chạy.
- Chỉ hỗ trợ **Paper** ở trạng thái hiện tại. Không tuyên bố hỗ trợ Spigot/Purpur/Folia cho tới khi có bài test runtime tương ứng.

POM biên dịch mặc định theo API tối thiểu `1.21.4-R0.1-SNAPSHOT`; CI biên dịch và chạy toàn bộ test với API
Paper 26.3 stable. Nhờ vậy code không vô tình gọi API chỉ tồn tại ở phiên bản mới, còn bytecode Java 21 có thể
chạy trên runtime Java mới hơn.

## Build và kiểm thử

    mvn -B clean verify

`verify` chạy bộ test thuần JDK (mã hóa, giao thức, keystore, gate, vector chuẩn `protocol-vectors-v4.json`).
File: `target/LegendaryPluginAddon-4.0.0.jar` -> thư mục `plugins/`.

GitHub Actions kiểm tra ba đích:
1. Paper 1.21.4 / JDK 21 — phiên bản tối thiểu.
2. Paper 26.3 stable / JDK 25 — dòng stable mới nhất đã xác minh.
3. Paper 26.4.1 preview / JDK 25 — job riêng, không chặn build stable nếu preview thay đổi API.

Có thể override API dùng để biên dịch:

    mvn -B -Dpaper.api.version=26.3.build.278-stable clean verify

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

## Verification Gate

Mỗi người chơi vào trạng thái **PENDING** cho tới khi nộp một báo cáo hợp lệ (đã giải mã, giải nén, phân
tích được) -> **VERIFIED**. Khi còn PENDING, plugin hủy: tương tác khối/thực thể, mở kho, đặt/phá khối, vứt/nhặt
đồ. Người có quyền `legendary.addon.bypass.handshake` được miễn (tính động, đổi quyền có hiệu lực ngay).
Lỗi bất ngờ trong gate luôn **đóng** (hạn chế người chơi, không mở). Cấu hình:

    verification-gate:
      enabled: true
      revert-on-heartbeat-failure: false
      message-cooldown-seconds: 3

Gate xét theo "đã nộp báo cáo hợp lệ", **không** theo allowlist (mod lạ chỉ báo staff). ContainerGuard không
tiết lộ rương thật cho người chơi đang bị hạn chế.

## AntiESP và lựa chọn công nghệ

ContainerGuard hiện tại **chưa phải** packet-level AntiESP. Khi triển khai module mới, hướng công nghệ đã chọn:

- **PacketEvents 2.15.0+** cho packet interception; nhánh 2.15.x có hỗ trợ Minecraft 1.21.x và 26.4.
  PacketEvents là dependency server, không shade một bản riêng vào plugin để tránh nhiều instance thư viện.
- **Paper Anti-Xray** là lớp nền native cho quặng; không viết lại phần Paper đã cung cấp.
- Visibility/ray-tracing engine riêng cho dữ liệu container, entity và công trình bị che; chỉ xử lý snapshot bất biến
  ở worker thread, không truy cập Bukkit World từ luồng phụ.
- Không sao chép source của plugin khác trước khi rà giấy phép và điều kiện phân phối. Tích hợp bên ngoài chỉ thực hiện
  khi dependency, load order, API contract và fallback đã được kiểm tra.

Những mục trên là kiến trúc mục tiêu, **chưa được tính là tính năng đã triển khai**.


## AntiESP packet-level integration

LegendaryPaper can delegate the actual packet masking to the standalone **Raytrace** engine. This is the recommended
protection path for hidden terrain, containers, block-entity/NBT, ores, entities, entity metadata/equipment,
lighting, particles, sounds and hidden block activity.

1. Install a Paper/Folia build of [Raytrace](https://modrinth.com/plugin/n1FzYQnj) separately in `plugins/`.
   Raytrace currently advertises support for Minecraft 1.21.x and 26.x. Its license is **GPL-3.0-only**; keep its
   own jar, source and license notices intact. LegendaryPaper does not bundle or copy Raytrace source.
2. Configure Raytrace's own `config.yml` under `worlds:` for every world that must be protected
   (for example `world`, `world_nether`, and `world_the_end`). Raytrace only protects worlds enabled in that file.
3. Restart the server. LegendaryPaper discovers the published `RaytraceAPI` through the provider's class loader.
   For worlds where `RaytraceAPI.isWorldProtected(world)` is true, the old fake-block ContainerGuard deliberately
   stands down so it cannot race or overwrite Raytrace's packet output.
4. Run `/legendary antiesp`. It reports whether the Raytrace API is active and whether the current player's world
   is protected. After teleport/world changes, LegendaryPaper asks the provider to reset that player's visibility state.

Optional packet diagnostics:

- Install [PacketEvents](https://modrinth.com/plugin/packetevents) **2.15.1 or newer** separately in `plugins/`.
  PacketEvents 2.15.1 includes 26.4 support and fixes to packet handling. Its license is **GPL-3.0-only**; its jar is
  not bundled by LegendaryPaper.
- LegendaryPaper registers a read-only PacketEvents `MONITOR` listener when the plugin is present. It counts
  outbound chunk, block update, block-entity, entity spawn/state and hidden-activity packet families per player.
- Use `/legendary packets <player>` to inspect those counters. The listener does **not** cancel or rewrite packets;
  it is telemetry, not a second filtering engine. Counters reset when the player disconnects.

When Raytrace is not installed, LegendaryPaper keeps the legacy ContainerGuard fallback for configured containers.
That fallback still uses `Player#sendBlockChange` after the real chunk is sent and **is not packet-level AntiESP**.
Do not claim full ESP protection for worlds not protected by Raytrace. PacketEvents telemetry alone does not hide data.

### AntiESP operational limits

Raytrace's visibility engine and self-checks are maintained by its own project. Review its world configuration,
startup self-check summary and performance settings on the actual server. In particular:

- Enable protection separately for each world; unlisted worlds are not protected.
- A client can legitimately read data that the server has sent because it is visible to that client.
- Packet counters are observations only; they do not prove that no sensitive packet escaped.
- Do not run a second plugin that rewrites the same chunk/entity packets unless packet ordering and compatibility
  have been verified. Double masking can cause false blocks, stale entity state and broken interactions.
- Paper Anti-Xray remains suitable for native ore obfuscation, but do not stack multiple terrain-mask engines in the
  same world without testing their packet order and reveal behavior.

## Lệnh (`/legendary`, alias `/lg`, `/laddon`, `/modguard`) - quyền `legendary.addon.admin`

`reload`, `info <người>` (hiện PENDING/VERIFIED), `allow <modid> <sha256|*>`, `disallow <modid> [sha256|*]`,
`allowall <người>`, `list [modid]`, `guard-status`, `exportkey`. Lệnh dùng Brigadier (có gợi ý tab).
Đổi `handshake.key-id` cần **khởi động lại**; `reload` chỉ cảnh báo.

## Quyền

`legendary.addon.admin`, `legendary.addon.notify` (mặc định OP), `legendary.addon.bypass.handshake`
(không ai; cho người chơi Bedrock/Geyser), `legendary.addon.bypass.containerguard` (mặc định OP).

## Giao thức v4

Challenge 159 byte ký Ed25519 (+ khóa X25519 tạm), báo cáo chia chunk AES-256-GCM với khóa HKDF-SHA256 và AAD
ràng buộc phiên bản/keyId/challengeId/chỉ số. Giới hạn: tối đa 16 chunk, 393.216 byte mã hóa, giải nén <= 2 MiB
và tỷ lệ 20:1, zlib không được thừa byte, <= 4096 mục, challenge tối đa 30 giây tuổi. Chỉ hủy bộ đếm giờ kick
SAU KHI báo cáo giải mã + giải nén + phân tích thành công.

## Cấu hình

`config.yml` có `config-version: 2`. Khi nâng cấp từ bản cũ, plugin sao lưu `config.yml.bak-v<N>`, bổ sung khóa
còn thiếu (kèm chú thích) và thay thông điệp kick mặc định cũ nhắc "Fabric 1.20.4". Ghi file lỗi thì không làm
plugin dừng.

## Giới hạn cần biết

- Client không được xác thực bằng mật mã: một chương trình tự viết vẫn nộp được báo cáo "sạch" đúng định dạng.
  Đây là giới hạn bản chất. Gate chỉ buộc **có** một báo cáo hợp lệ, không chứng minh client trung thực.
- Gate hiện không bao phủ mọi hành vi trong game; một số hành động (ví dụ tấn công thực thể, dùng phương tiện,
  một số sự kiện chất lỏng và lệnh) vẫn cần được rà soát/bổ sung.
- ContainerGuard hiện dùng `Player#sendBlockChange` sau khi chunk thật đã được client nhận; **không được coi đây
  là bảo vệ packet-level chống ESP**. Dữ liệu block entity/NBT trong chunk và các packet cập nhật khác chưa được lọc.
- OP / người có quyền bypass nhìn thấy rương thật (ContainerGuard cũng bypass cho
  `legendary.addon.bypass.containerguard`).
- **Folia chưa được xác nhận hỗ trợ**; phải hoàn tất sửa state theo region và chạy test Folia trước khi công bố.
- Quyền file khóa private (`600`) chỉ áp dụng trên hệ POSIX; trên Windows hãy tự giới hạn quyền thư mục `keys/`.

## Mức độ xác minh

CI thành công chỉ chứng minh biên dịch và unit test trên API được chọn. Nó không thay thế kiểm thử trên server thật,
packet inspection, benchmark 100 người chơi hoặc xác minh tương thích mod client.
