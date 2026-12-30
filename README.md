# Aetheris Paper (Paper 1.21.4+) v4.0.0

Plugin Paper xác thực client **Aetheris client mod**, đối chiếu allowlist, cảnh báo staff, chặn người chơi chưa
xác minh tương tác với thế giới (Verification Gate), và bổ sung Entity Occlusion / Interaction Guard độc lập trên Paper API. ContainerGuard cũ chỉ còn là ngụy trang hiển thị phụ. Giao thức mạng: **v4** (không tương thích v3; mod và plugin phải cùng bản 4.0.0).

## Nền tảng và phiên bản hỗ trợ

- **Phiên bản tối thiểu:** Paper **1.21.4**.
- **Dòng stable đã đưa vào CI:** Paper **1.21.4 → 26.3** (26.3 là dòng stable mới nhất đã xác minh tại thời điểm cập nhật).
- **Preview đã qua CI:** Paper **26.4.1 beta** cũng build và chạy test thành công, nhưng vẫn là preview; không được coi là cam kết hỗ trợ stable.
- **Java:** bytecode phát hành là Java 21. Dùng Java 21 cho Paper 1.21.4–1.21.11; Paper 26.1+ yêu cầu Java 25 khi chạy.
- Chỉ hỗ trợ **Paper** ở trạng thái hiện tại. Không tuyên bố hỗ trợ Spigot/Purpur/Folia cho tới khi có bài test runtime tương ứng.

POM biên dịch mặc định theo API tối thiểu `1.21.4-R0.1-SNAPSHOT`; CI kiểm tra cả API 1.21.4, 26.3 stable và
26.4.1 beta. Bytecode Java 21 chạy được trên runtime Java mới hơn; Paper 26.1+ vẫn cần Java 25 để chạy server.

## Build và kiểm thử

    mvn -B clean verify

`verify` chạy bộ test thuần JDK (mã hóa, giao thức, keystore, gate, vector chuẩn `protocol-vectors-v4.json`).
File: `target/AetherisPaper-4.0.0.jar` -> thư mục `plugins/`.

GitHub Actions kiểm tra ba đích:
1. Paper 1.21.4 / JDK 21 — phiên bản tối thiểu.
2. Paper 26.3 stable / JDK 25 — dòng stable mới nhất đã xác minh.
3. Paper 26.4.1 beta / JDK 25 — job preview riêng; lượt kiểm tra hiện tại cũng đã thành công.

Có thể override API dùng để biên dịch:

    mvn -B -Dpaper.api.version=26.3.build.278-stable clean verify

## Cài đặt

1. Chạy server một lần: plugin tự sinh `plugins/AetherisPaper/keys/server_1_private.key` và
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

Gate xét theo "đã nộp báo cáo hợp lệ", **không** theo allowlist (mod lạ chỉ báo staff). Khi PENDING, gate chặn sát thương do người chơi gây ra (đòn trực tiếp và projectile), khởi chạy projectile, bucket/fill/capture, mount, click/drag inventory, câu cá, shearing/leashing, vào giường, harvest, tiêu thụ vật phẩm và đổi tay, ngoài các tương tác khối/thực thể, mở kho, drop/pickup. Chat và lệnh server không bị chặn toàn cục. Đây không phải packet firewall và không thể bảo đảm PENDING không nhận dữ liệu thế giới.

## Standalone AntiESP (không phụ thuộc plugin khác)

### Tối ưu hiệu năng AntiESP

- Entity Occlusion không gọi `getNearbyEntities()` quanh từng người chơi mỗi lượt. Danh sách mục tiêu được tạo từ `PlayerTrackEntityEvent` và dọn qua `PlayerUntrackEntityEvent`.
- Mỗi người chơi rà soát tối đa `max-checks-per-pass` entity mỗi lượt định kỳ; hàng đợi vòng tròn chia tải. Khi join/enable/reload, một lần catch-up nạp candidate đang có trong vùng nhìn; không truy vấn toàn vùng ở mỗi lượt scan. ID stale cũng tiêu thụ ngân sách.
- Chu kỳ mặc định là 30 tick (1,5 giây), tác vụ được lệch pha theo UUID để tránh tất cả người chơi cùng raytrace trên một tick.
- Trong mỗi lượt, vị trí người chơi và vector mắt được chụp một lần; phép tính khoảng cách dùng tọa độ trực tiếp thay vì cấp phát nhiều `Location` cho từng candidate.
- Raycast thử tâm hitbox trước; chỉ khi bị che mới kiểm tra thêm bốn điểm. Đường ray xác nhận chunk đã tải trước, tránh ép server tải chunk ngoài tầm nhìn.
- Interaction Guard cache kết quả cùng tick, tránh raycast lặp giữa BlockDamage/BlockBreak/Interact cho cùng một mục tiêu.
- `/aetheris antiesp` hiển thị số candidate, checks, thời gian scan trung bình/tối đa, lượng raycast phát sinh từ `PlayerTrackEntityEvent` và thời gian xử lý trung bình/tối đa của event này. Raycast đầu tiên trong event là đồng bộ và không thuộc `max-checks-per-pass`; mới được đo, chưa có benchmark trên server thật.

Cấu hình hiện tại dùng các giá trị khởi điểm `max-distance: 64`, `update-interval-ticks: 30`, `max-checks-per-pass: 32`. Đây **chưa phải kết quả benchmark** trên server thật 2 vCPU; không tuyên bố các giá trị này là tối ưu. Mỗi người chơi được xử lý tối đa 32 ID candidate trong mỗi lượt định kỳ 1,5 giây. Raycast phát sinh ngay trong `PlayerTrackEntityEvent` vẫn chạy đồng bộ ngoài ngân sách này.

Lệnh `/aetheris antiesp` hiển thị số candidate/check, thời gian scan định kỳ và số lượt/thời gian raycast đồng bộ từ `PlayerTrackEntityEvent`. Muốn tinh chỉnh CPU, hãy đo cùng một workload trên server thử nghiệm trước và sau khi chỉ thay đổi một tham số; theo dõi cả thời gian event lẫn độ trễ ẩn entity. Không nên áp dụng một giá trị “tối ưu” khi chưa có số đo tương ứng.


AetherisPaper không khai báo hoặc yêu cầu Raytrace, PacketEvents hay ProtocolLib. Lớp AntiESP hiện dùng trực tiếp Paper API:

- **Entity Occlusion:** hủy `PlayerTrackEntityEvent` khi entity bị vật cản che khuất, ngăn lần bắt đầu track đó gửi entity tới người chơi. Với entity đã từng được hiển thị, plugin rà soát line-of-sight theo chu kỳ và ẩn/hiện lại bằng API `Player#hideEntity` / `showEntity`.
- **Interaction Guard:** raytrace từ mắt nhân vật thật tới block/entity được tương tác hoặc tấn công; đồng thời tôn trọng các thuộc tính reach `BLOCK_INTERACTION_RANGE` / `ENTITY_INTERACTION_RANGE` của Paper. Lớp này ngăn tương tác xuyên tường hoặc tương tác từ camera FreeCam khi nhân vật thật vẫn đứng sau vật cản.
- **Paper Anti-Xray:** sử dụng obfuscation tích hợp cho quặng và block cấu hình. Đây là chức năng native của Paper, không phải plugin phụ; cấu hình theo world và cần restart để áp dụng.
- **Không dò FreeCam trực tiếp:** camera client-side không gửi vị trí camera về server. Plugin chỉ có thể bảo vệ những dữ liệu và hành động server còn kiểm soát.

### Cấu hình Paper Anti-Xray

Trong `config/paper-world-defaults.yml`, bật Anti-Xray cho world mặc định (mỗi world có thể override bằng file cấu hình riêng):

```yaml
anticheat:
  anti-xray:
    enabled: true
    engine-mode: 2
    max-block-height: 64
    update-radius: 2
    use-permission: false
    hidden-blocks:
      - copper_ore
      - deepslate_copper_ore
      - gold_ore
      - deepslate_gold_ore
      - iron_ore
      - deepslate_iron_ore
      - coal_ore
      - deepslate_coal_ore
      - lapis_ore
      - deepslate_lapis_ore
      - diamond_ore
      - deepslate_diamond_ore
      - redstone_ore
      - deepslate_redstone_ore
      - emerald_ore
      - deepslate_emerald_ore
    replacement-blocks:
      - chest
      - stone
      - deepslate
      - netherrack
      - andesite
```

- `engine-mode: 1` nhẹ hơn; `2` thay cả hidden-blocks và replacement-blocks bằng hidden-blocks ngẫu nhiên; `3` hoạt động tương tự mode 2 nhưng randomize theo từng lớp chunk và có thể giảm lưu lượng khi join. Cần benchmark với world và số người chơi thực tế.
- `max-block-height` phải phù hợp tầng quặng của world và là bội số 16.
- PaperMC docs cho phép đưa `chest` vào `replacement-blocks` (không phải `hidden-blocks`) để obfuscate buried treasure. Điều này không đồng nghĩa mọi block entity hoặc mọi NBT của chest/shulker/spawner/hopper đều được lọc.
- Paper Anti-Xray không phải bộ lọc tổng quát cho mọi block entity. Không được suy ra sound, particle hay PieRay đều đã bị chặn chỉ vì engine-mode bật.
- Phải cấu hình từng world cần bảo vệ; không giả định một file defaults ghi đè mọi thiết lập per-world.

### Bảo vệ seed

Với world chưa tạo hết địa hình, có thể cân nhắc `feature-seeds.generate-random-seeds-for-all: true` trong cấu hình Paper của world và cấu hình structure seeds tương ứng. Các thiết lập này chủ yếu ảnh hưởng chunk/structure được tạo sau đó, không thay đổi địa hình đã sinh. Tên và vị trí cấu hình seed phụ thuộc nhánh Paper; trên nhánh 26.4 có mục `structure-seeds` riêng và đã có báo cáo lỗi khi bật đồng thời random feature seeds với structure-seeds. Kiểm tra log khởi động và cấu hình world sau khi restart trước khi triển khai.

### Giới hạn bảo vệ hiện tại

- Entity Occlusion chỉ lọc entity tracker, không sửa chunk packet hoặc block-entity NBT. Player entity được loại khỏi AntiESP vì Paper hideEntity cũng gỡ Player khỏi tab list; do đó người chơi khác vẫn hiển thị trong tab list và không bị ẩn bởi AntiESP. Việc này có nghĩa AntiESP hiện không che Player entity.
- Interaction Guard ngăn tương tác từ góc nhìn không khớp với mắt nhân vật thật; nó không chứng minh người chơi không bật FreeCam.
- Paper Anti-Xray xử lý block obfuscation theo cấu hình. Storage-ESP/PieRay dựa trên tile-entity data, âm thanh, particle hoặc debug telemetry chưa được bảo đảm triệt tiêu hoàn toàn bằng public Paper API.
- `ContainerGuard` cũ dùng `Player#sendBlockChange` sau khi chunk đã gửi. Nó chỉ là visual disguise phụ, không phải packet-level AntiESP và mặc định đã tắt.
- Nether Roof/bedrock masking và packet-level masking toàn diện cho chest/shulker/spawner cần một bộ lọc packet riêng trong plugin, được kiểm thử theo từng dòng Minecraft; các phần này chưa được tuyên bố hoàn tất ở bản hiện tại.
- Rà soát entity có độ trễ theo `update-interval-ticks`; giảm interval giúp pop-in ít hơn nhưng tăng CPU. Cần kiểm thử trên server thực trước khi bật cho toàn bộ người chơi.
- CI chỉ kiểm chứng compile/unit tests; không thay thế kiểm thử FreeCam/ESP thực tế, packet capture, benchmark người chơi đông hoặc kiểm tra chunk desync.

## Lệnh (`/aetheris`; alias tương thích `/legendary`, `/lg`, `/laddon`, `/modguard`) - quyền `legendary.addon.admin`

`reload`, `info <người>` (hiện PENDING/VERIFIED), `allow <modid> <sha256|*>`, `disallow <modid> [sha256|*]`,
`allowall <người>`, `list [modid]`, `guard-status`, `antiesp`, `exportkey`.
Lệnh dùng Brigadier (có gợi ý tab).
Đổi `handshake.key-id` cần **khởi động lại**; `reload` chỉ cảnh báo.

## Quyền

`legendary.addon.admin`, `legendary.addon.notify` (mặc định OP), `legendary.addon.bypass.handshake`
(không ai; cho người chơi Bedrock/Geyser), `legendary.addon.bypass.containerguard` (mặc định OP), `legendary.addon.bypass.antiesp` (mặc định OP).

## Đổi thương hiệu và tương thích cũ

Tên hiển thị và lệnh chính đã chuyển sang Aetheris. Để không bắt admin cấu hình lại quyền, permission node `legendary.addon.*` được giữ nguyên; `/legendary`, `/lg`, `/laddon`, `/modguard` là alias tương thích. Mod ID `legendarymod`, channel `legendary:challenge` / `legendary:report`, tên file trust-anchor cũ và chuỗi miền ký của handshake là thành phần wire v4, tuyệt đối không đổi trong đợt rebrand này.

## Giao thức v4

Challenge 159 byte ký Ed25519 (+ khóa X25519 tạm), báo cáo chia chunk AES-256-GCM với khóa HKDF-SHA256 và AAD
ràng buộc phiên bản/keyId/challengeId/chỉ số. Giới hạn: tối đa 16 chunk, 393.216 byte mã hóa, giải nén <= 2 MiB
và tỷ lệ 20:1, zlib không được thừa byte, <= 4096 mục, challenge tối đa 30 giây tuổi. Chỉ hủy bộ đếm giờ kick
SAU KHI báo cáo giải mã + giải nén + phân tích thành công.

## Cấu hình

`config.yml` có `config-version: 6`. Khi nâng cấp từ bản cũ, plugin sao lưu `config.yml.bak-v<N>`, bổ sung khóa
còn thiếu (kèm chú thích), đổi các thông điệp mặc định chưa tùy chỉnh sang thương hiệu Aetheris, thay chuỗi kick v3 cũ nhắc "Fabric 1.20.4" và chỉ điều chỉnh hai giá trị AntiESP
nếu chúng vẫn đúng bằng mặc định cũ của v4 (20 tick / 48 checks). Các giá trị người dùng đã tùy chỉnh khác được giữ nguyên.
Ghi file lỗi thì không làm plugin dừng.

## Giới hạn cần biết

- Client không được xác thực bằng mật mã: một chương trình tự viết vẫn nộp được báo cáo "sạch" đúng định dạng.
  Đây là giới hạn bản chất. Gate chỉ buộc **có** một báo cáo hợp lệ, không chứng minh client trung thực.
- Gate không khóa lệnh/chat toàn cục. Hành động mà API không cung cấp event cancellable phù hợp, hoặc bị plugin khác tự bật lại, vẫn cần kiểm thử riêng.
- Entity Occlusion chỉ lọc entity tracker; nó không sửa chunk packet hoặc block-entity NBT và không thu hồi tọa độ đã từng được gửi khi entity còn nhìn thấy.
- ContainerGuard cũ dùng `Player#sendBlockChange` sau khi chunk đã gửi; đó chỉ là visual disguise phụ, mặc định tắt và không phải packet-level AntiESP.
- OP / người có quyền bypass nhìn thấy rương thật (ContainerGuard cũng bypass cho
  `legendary.addon.bypass.containerguard`).
- **Folia chưa được xác nhận hỗ trợ**; phải hoàn tất sửa state theo region và chạy test Folia trước khi công bố.
- Quyền file khóa private (`600`) chỉ áp dụng trên hệ POSIX; trên Windows hãy tự giới hạn quyền thư mục `keys/`.

## Mức độ xác minh

CI thành công chỉ chứng minh biên dịch và unit test trên API được chọn. Nó không thay thế kiểm thử trên server thật,
packet inspection, benchmark 100 người chơi hoặc xác minh tương thích mod client.
