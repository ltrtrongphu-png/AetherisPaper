# Changelog - Aetheris Paper

## [Unreleased] — Aetheris rebrand and reliability fixes

- Rebranded the Paper plugin display name, command root and published artifact as Aetheris. `/legendary`, `/lg`, `/laddon` and `/modguard` remain command aliases; legacy `legendary.addon.*` permissions and all v4 wire identifiers are unchanged.
- Added copy-forward migration from `plugins/LegendaryPluginAddon/` to `plugins/AetherisPaper/` without deleting the old folder or overwriting existing files in the new folder.
- Added config-version 6 migration for exact, unmodified shipped brand strings only; customized messages remain unchanged.
- Fixed Entity Occlusion candidate loss on teleport and seed currently nearby entities when starting/reloading for online players.
- Added metrics for synchronous raycasts performed inside `PlayerTrackEntityEvent`; this path remains outside `max-checks-per-pass` and has not yet been benchmarked on a live 2-vCPU server.
- Interaction Guard now checks reach only for direct `ENTITY_ATTACK`, not sweep/thorns; visibility rays ignore unrelated dropped items and experience orbs.
- Connected Paper per-player chunk load/unload events to ContainerGuard's existing client-side disguise tracking.
- Made allowlist reload snapshots revision-aware so a concurrent allow/disallow command wins over a stale file read.
- Verification Gate now also cancels player attacks/projectile launches, inventory clicks/drags, buckets, mounts, fishing, shearing/leashing, bed entry, harvesting, consuming and hand swaps while PENDING.
- Updated Paper runtime smoke fixtures to verify copy-forward migration, config-version 6, preserved custom values, and the legacy command alias.
- No change to handshake v4, `protocol-vectors-v4.json`, Paper 1.21.4 minimum, Java 21 bytecode or permission nodes. Folia and packet/NBT filtering remain out of scope.
- Confirmed that hiding a Player through Paper hideEntity also removes that player from the viewer's tab list; AntiESP now excludes Player entities and keeps them listed. Non-player entity occlusion remains enabled.

## [Unreleased]

- Replaced optional Raytrace/PacketEvents bridges with standalone Paper API Entity Occlusion and line-of-sight Interaction Guard.
- Removed external server soft-dependencies from `paper-plugin.yml`; the addon no longer requires an AntiESP companion plugin.
- Disabled the legacy ContainerGuard visual disguise by default and documented that it does not filter chunk or block-entity NBT packets.
- Added AntiESP settings and bumped config migration to version 4.
- Reworked Entity Occlusion into event-fed candidates with a bounded round-robin queue and staggered player schedulers.
- Reduced raycast allocations, guarded unloaded chunks and cached duplicate same-tick Interaction Guard decisions.
- Fixed stale queue cleanup so every dequeued candidate, including stale IDs, consumes the per-player pass budget.
- Kept 30 ticks / 32 candidates as provisional starting defaults; no live 2-vCPU benchmark has been run, and no performance optimum is claimed.
- Reused per-scan player coordinates/eye snapshots to avoid repeated Location allocations.
- Coalesced asynchronous flagged-mod log writes so simultaneous alerts share one file-writer task.
- Bumped config migration to version 5 and added regression coverage for the new defaults and preserved custom values.


## Previous optional provider prototype (removed)

- An earlier build included a reflective Raytrace bridge and read-only PacketEvents telemetry. Both integrations are removed from the current standalone build.
- The legacy ContainerGuard remains an optional visual disguise only; it does not filter chunk or block-entity NBT packets.
## Previous compatibility baseline (Paper 1.21.4+)
- Hạ API baseline từ Paper 26.3 xuống **Paper 1.21.4**; `api-version: '1.21.4'` để server 1.21.4 không từ chối plugin.
- Hạ bytecode mục tiêu xuống **Java 21**; tương thích runtime Java 25 trên Paper 26.1+.
- CI kiểm tra Paper 1.21.4/JDK 21 và Paper 26.3 stable/JDK 25; Paper 26.4.1 beta là job preview riêng, không chặn build stable.
- Ghi chú định hướng PacketEvents trước đây đã được thay thế bởi triển khai standalone Paper API trong mục [Unreleased] phía trên.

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
- Đổi tên ModGuard -> AetherisPaper (`com.legendary.addon`, `/aetheris`, quyền `legendary.addon.*`).
- Giao thức v3: server có danh tính Ed25519 tự sinh/lưu; mỗi challenge ký bằng Ed25519, kèm khóa X25519 tạm thời.
- Giải mã từng chunk AES-256-GCM (khóa HKDF-SHA256), ghép, giải nén có giới hạn chống zip bomb.
- Bỏ mục `secret` trong `config.yml` và toàn bộ logic kiểm tra secret.
- Thêm `/aetheris exportkey`; thêm alias `lg`, `laddon`, `modguard`.
- Sửa lỗi bảo mật: bản nháp hủy bộ đếm giờ kick trước khi kiểm tra nội dung báo cáo. Nay chỉ hủy sau khi xác minh.
- Sửa lỗi layering: plugin không còn import code của mod.
- Giữ nguyên: ContainerGuard (kể cả piston/catch-up), allowlist, nhịp tim.
