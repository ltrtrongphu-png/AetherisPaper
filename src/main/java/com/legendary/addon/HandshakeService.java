package com.legendary.addon;

import com.legendary.addon.AllowlistManager.Violation;
import com.legendary.addon.HandshakeCodec.ChunkHeader;
import com.legendary.addon.HandshakeCodec.FailureReason;
import com.legendary.addon.HandshakeCodec.HandshakeException;
import com.legendary.addon.HandshakeCodec.ModEntry;
import com.legendary.addon.HandshakeCodec.OutgoingChallenge;
import com.legendary.addon.HandshakeCodec.ReportContents;
import com.legendary.addon.HandshakeCodec.ServerIdentity;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Điều phối handshake mật mã (Ed25519 + X25519 ECDH + HKDF + AES-256-GCM, wire v4): tạo phiên khi người chơi vào,
 * gửi challenge đã ký khi client đăng ký kênh, ghép các chunk (ReportAssembler), giải mã + giải nén + phân tích,
 * đối chiếu allowlist, xử lý hết hạn, lặp lại định kỳ ("nhịp tim") và cập nhật cổng xác minh PENDING/VERIFIED.
 *
 * Phân luồng: nhận gói + ghép chunk (rẻ) chạy ở luồng của sự kiện nhận plugin message. Phần NẶNG (X25519, AES-GCM,
 * inflate tới 2 MiB, parse tới 4096 mục) chạy ở bộ lập lịch bất đồng bộ, rồi kết quả được áp dụng trở lại bằng
 * {@code player.getScheduler()} và chỉ khi vòng đó VẪN là vòng hiện tại của phiên (chống kết quả cũ ghi đè).
 * Chỉ lưu UUID và dữ liệu thuần (không giữ object Player lâu); dọn sạch khi người chơi thoát.
 */
public final class HandshakeService {

    public record PlayerReport(String modVersion, List<ModEntry> entries, long receivedAtMillis) {
    }

    private static final int MAX_INVALID_RESPONSES_PER_ROUND = 5;
    private static final int MAX_RESPONSES_PER_ROUND = HandshakeCodec.MAX_CHUNKS * 2;
    private static final int MAX_INVALID_NOTIFICATIONS_PER_SESSION = 3;
    private static final int MAX_REVERT_RETRIES = 3;

    /** Trạng thái của MỘT vòng challenge/response. Vòng mới hoàn toàn thay thế vòng cũ (không cộng dồn). */
    private static final class Round {
        final OutgoingChallenge challenge;
        final ReportAssembler assembler;
        boolean processing;
        boolean finished;
        int invalidCount;
        int receivedCount;

        Round(OutgoingChallenge challenge) {
            this.challenge = challenge;
            this.assembler = new ReportAssembler(challenge);
        }
    }

    /** Trạng thái của MỘT người chơi, tồn tại suốt kết nối, xuyên suốt nhiều vòng. */
    private static final class Session {
        boolean verifiedOnce;
        boolean bypassActive;
        FailureReason lastNotifiedInvalidReason;
        int invalidNotificationCount;
        boolean missingNotified;
        boolean heartbeatFailureNotified;
        int revertRetries;
        FailureReason lastFailure;
        Round round;
        ScheduledTask joinTimeoutTask;
        ScheduledTask heartbeatTask;
        ScheduledTask heartbeatTimeoutTask;
        ScheduledTask bypassMonitorTask;

        void cancelAll() {
            if (joinTimeoutTask != null) joinTimeoutTask.cancel();
            if (heartbeatTask != null) heartbeatTask.cancel();
            if (heartbeatTimeoutTask != null) heartbeatTimeoutTask.cancel();
            if (bypassMonitorTask != null) bypassMonitorTask.cancel();
        }
    }

    private final LegendaryAddonPlugin plugin;
    private final AllowlistManager allowlist;
    private final StaffNotifier notifier;
    private final ServerIdentity identity;
    private final VerificationRegistry registry = new VerificationRegistry();
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, PlayerReport> reports = new ConcurrentHashMap<>();

    public HandshakeService(LegendaryAddonPlugin plugin, AllowlistManager allowlist, StaffNotifier notifier, ServerIdentity identity) {
        this.plugin = plugin;
        this.allowlist = allowlist;
        this.notifier = notifier;
        this.identity = identity;
    }

    public ServerIdentity identity() {
        return identity;
    }

    public VerificationRegistry registry() {
        return registry;
    }

    /** true nếu người chơi đang bị cổng xác minh chặn thao tác. Fail-closed: người lạ được coi là chưa xác minh. */
    public boolean isRestricted(Player player) {
        return registry.isRestricted(player.getUniqueId(), plugin.settings().gateEnabled(),
                player.hasPermission(LegendaryAddonPlugin.PERM_BYPASS));
    }

    public void start(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        UUID id = player.getUniqueId();
        registry.markPending(id);
        Session fresh = new Session();
        fresh.bypassActive = player.hasPermission(LegendaryAddonPlugin.PERM_BYPASS);
        Session previous = sessions.put(id, fresh);
        if (previous != null) {
            previous.cancelAll();
        }

        // Keep a session even for bypassed players: permissions can be revoked while they remain online.
        if (!fresh.bypassActive) {
            scheduleJoinTimeout(player, id, fresh);
        }
        fresh.bypassMonitorTask = player.getScheduler().runAtFixedRate(
                plugin, task -> reconcileBypass(id), null, 20L, 20L);
        if (fresh.bypassMonitorTask == null) {
            plugin.getComponentLogger().warn("Không thể lập lịch theo dõi quyền bypass của {}; nếu quyền đổi, yêu cầu người chơi vào lại.",
                    player.getName());
        }
    }

    private void scheduleJoinTimeout(Player player, UUID id, Session session) {
        if (session.joinTimeoutTask != null) {
            session.joinTimeoutTask.cancel();
        }
        long delayTicks = Math.max(1L, plugin.settings().timeoutSeconds() * 20L);
        session.joinTimeoutTask = player.getScheduler().runDelayed(
                plugin, task -> onJoinTimeout(id), null, delayTicks);
    }

    /** Runs on the player's scheduler and makes bypass grant/revocation effective without reconnecting. */
    private void reconcileBypass(UUID id) {
        Session session = sessions.get(id);
        Player player = Bukkit.getPlayer(id);
        if (session == null || player == null || !player.isOnline()) {
            return;
        }
        boolean bypassNow = player.hasPermission(LegendaryAddonPlugin.PERM_BYPASS);
        if (bypassNow == session.bypassActive) {
            return;
        }
        session.bypassActive = bypassNow;
        if (bypassNow) {
            cancelTask(session.joinTimeoutTask);
            session.joinTimeoutTask = null;
            cancelTask(session.heartbeatTask);
            session.heartbeatTask = null;
            cancelTask(session.heartbeatTimeoutTask);
            session.heartbeatTimeoutTask = null;
            session.round = null; // discard any decode that completes after bypass is granted
            return;
        }

        if (!session.verifiedOnce) {
            registry.markPending(id);
            scheduleJoinTimeout(player, id, session);
            if (player.getListeningPluginChannels().contains(HandshakeCodec.CHALLENGE_CHANNEL)) {
                sendChallenge(player, session);
            }
        } else {
            // Previously verified players retain VERIFIED state; resume periodic verification.
            scheduleHeartbeat(player, session);
        }
    }

    private static void cancelTask(ScheduledTask task) {
        if (task != null) {
            task.cancel();
        }
    }

    public void onChannelRegistered(Player player) {
        if (player == null || !player.isOnline() || player.hasPermission(LegendaryAddonPlugin.PERM_BYPASS)) {
            return;
        }
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            start(player);
            session = sessions.get(player.getUniqueId());
        }
        if (session == null || session.verifiedOnce || session.round != null || session.bypassActive) {
            return;
        }
        sendChallenge(player, session);
    }

    private void sendChallenge(Player player, Session session) {
        try {
            OutgoingChallenge outgoing = HandshakeCodec.encodeChallenge(identity, HandshakeCodec.SCAN_FLAG_MODS);
            session.round = new Round(outgoing);
            player.sendPluginMessage(plugin, HandshakeCodec.CHALLENGE_CHANNEL, outgoing.wireBytes());
        } catch (GeneralSecurityException ex) {
            session.round = null;
            plugin.getComponentLogger().error("Không tạo được challenge cho {}", player.getName(), ex);
        }
    }

    /** Gọi khi nhận gói C2S. Chỉ làm việc nhẹ ở đây; phần nặng được chuyển sang luồng bất đồng bộ. */
    public void onResponse(Player player, byte[] data) {
        if (player == null || !player.isOnline() || player.hasPermission(LegendaryAddonPlugin.PERM_BYPASS)) {
            return;
        }
        Session session = sessions.get(player.getUniqueId());
        if (session == null || session.round == null) {
            return;
        }
        Round round = session.round;
        if (round.finished || round.processing) {
            return;
        }
        round.receivedCount++;
        if (round.invalidCount >= MAX_INVALID_RESPONSES_PER_ROUND || round.receivedCount > MAX_RESPONSES_PER_ROUND) {
            return;
        }
        ReportAssembler.Progress progress;
        try {
            progress = round.assembler.accept(data);
        } catch (HandshakeException ex) {
            onInvalid(player, session, round, ex.reason(), ex.getMessage());
            return;
        } catch (RuntimeException ex) {
            onInvalid(player, session, round, FailureReason.MALFORMED, "lỗi nội bộ khi ghép gói: " + ex);
            return;
        }
        if (progress == ReportAssembler.Progress.COMPLETE) {
            round.processing = true;
            dispatchDecode(player, session, round, round.assembler.completedChunks());
        }
    }

    private void dispatchDecode(Player player, Session session, Round round, List<ChunkHeader> chunks) {
        OutgoingChallenge challenge = round.challenge;
        Bukkit.getAsyncScheduler().runNow(plugin, task -> {
            ReportContents decoded = null;
            HandshakeException failure = null;
            try {
                decoded = ReportAssembler.decode(challenge, chunks);
            } catch (HandshakeException ex) {
                failure = ex;
            } catch (RuntimeException ex) {
                failure = new HandshakeException(FailureReason.MALFORMED, "lỗi nội bộ khi giải mã: " + ex);
            }
            final ReportContents report = decoded;
            final HandshakeException error = failure;
            ScheduledTask scheduled = player.getScheduler().run(plugin,
                    apply -> applyDecoded(player, session, round, report, error), null);
            if (scheduled == null) {
                round.processing = false; // người chơi đã bị gỡ khỏi bộ lập lịch (đã thoát)
            }
        });
    }

    /** Chạy trên luồng sở hữu người chơi. Bỏ qua nếu vòng này đã bị thay (heartbeat mới, vào lại, plugin tắt). */
    private void applyDecoded(Player player, Session session, Round round, ReportContents report, HandshakeException error) {
        UUID id = player.getUniqueId();
        if (sessions.get(id) != session || session.round != round) {
            return;
        }
        round.processing = false;
        if (!player.isOnline()) {
            return;
        }
        if (error != null || report == null) {
            round.assembler.reset(); // cho phép gửi lại trong CÙNG vòng; số lần lỗi vẫn bị đếm
            FailureReason reason = error == null ? FailureReason.MALFORMED : error.reason();
            onInvalid(player, session, round, reason, "giải mã/phân tích thất bại: " + (error == null ? "không rõ" : error.getMessage()));
            return;
        }
        completeRound(player, session, round, report);
    }

    private void completeRound(Player player, Session session, Round round, ReportContents report) {
        boolean firstTime = !session.verifiedOnce;
        UUID id = player.getUniqueId();

        // CHỈ hủy các bộ đếm giờ SAU KHI giải nén + phân tích thành công. Hủy sớm hơn là lỗ hổng: ECDH cho phép BẤT KỲ
        // AI mã hóa hợp lệ (client không được xác thực bằng mật mã), nên kẻ tấn công chỉ cần gửi một chunk mã hóa hợp lệ
        // chứa rác/zip-bomb để vô hiệu hóa việc kick vĩnh viễn.
        if (firstTime && session.joinTimeoutTask != null) {
            session.joinTimeoutTask.cancel();
            session.joinTimeoutTask = null;
        }
        if (session.heartbeatTimeoutTask != null) {
            session.heartbeatTimeoutTask.cancel();
            session.heartbeatTimeoutTask = null;
        }
        round.finished = true;
        session.verifiedOnce = true;
        session.heartbeatFailureNotified = false;
        session.revertRetries = 0;
        session.lastNotifiedInvalidReason = null;
        registry.markVerified(id);

        reports.put(id, new PlayerReport(report.modVersion(), report.entries(), System.currentTimeMillis()));
        List<Violation> violations = allowlist.evaluate(report.entries());
        if (violations.isEmpty()) {
            plugin.getComponentLogger().info("{} đã xác minh {} mod, tất cả hợp lệ.", player.getName(), report.entries().size());
        } else {
            plugin.getComponentLogger().info("{} có {} mod chưa được duyệt trong tổng {} mod.",
                    player.getName(), violations.size(), report.entries().size());
            notifier.alertViolations(player.getName(), id, report.modVersion(), violations);
        }

        if (firstTime) {
            scheduleHeartbeat(player, session);
        }
    }

    private void scheduleHeartbeat(Player player, Session session) {
        int minutes = plugin.settings().heartbeatMinutes();
        if (minutes <= 0) {
            return;
        }
        long periodTicks = minutes * 60L * 20L;
        session.heartbeatTask = player.getScheduler().runAtFixedRate(
                plugin, task -> onHeartbeatTick(player.getUniqueId()), null, periodTicks, periodTicks);
    }

    private void onHeartbeatTick(UUID id) {
        Session session = sessions.get(id);
        Player player = Bukkit.getPlayer(id);
        if (session == null || player == null || !player.isOnline() || session.bypassActive
                || player.hasPermission(LegendaryAddonPlugin.PERM_BYPASS)) {
            return;
        }
        challengeWithTimeout(player, session);
    }

    private void challengeWithTimeout(Player player, Session session) {
        UUID id = player.getUniqueId();
        if (session.heartbeatTimeoutTask != null) {
            session.heartbeatTimeoutTask.cancel();
        }
        sendChallenge(player, session);
        Round round = session.round;
        if (round == null) {
            return;
        }
        long delayTicks = Math.max(1L, plugin.settings().timeoutSeconds() * 20L);
        session.heartbeatTimeoutTask = player.getScheduler().runDelayed(plugin, task -> onHeartbeatTimeout(id, round), null, delayTicks);
    }

    private void onHeartbeatTimeout(UUID id, Round expectedRound) {
        Session session = sessions.get(id);
        if (session == null || session.bypassActive || session.round != expectedRound || expectedRound.finished) {
            return;
        }
        Player player = Bukkit.getPlayer(id);
        if (player == null || !player.isOnline()) {
            return;
        }
        Settings settings = plugin.settings();
        if (!session.heartbeatFailureNotified && settings.notifyMissingMod()) {
            session.heartbeatFailureNotified = true;
            notifier.alertText(player.getName() + " không phản hồi xác minh định kỳ (có thể do lag hoặc đã gỡ mod).");
        }
        if (settings.gateRevertOnHeartbeatFailure()) {
            registry.markPending(id); // khóa lại thao tác cho tới khi có báo cáo hợp lệ mới
            if (session.revertRetries < MAX_REVERT_RETRIES) {
                session.revertRetries++;
                challengeWithTimeout(player, session); // hỏi lại ngay, không bắt người chơi chờ cả chu kỳ nhịp tim
            }
        }
    }

    private void onInvalid(Player player, Session session, Round round, FailureReason reason, String detail) {
        session.lastFailure = reason;
        round.invalidCount++;
        if (round.invalidCount <= 3) {
            plugin.getComponentLogger().warn("Handshake không hợp lệ từ {}: {} ({})", player.getName(), reason, detail);
        }
        if (round.invalidCount == MAX_INVALID_RESPONSES_PER_ROUND) {
            plugin.getComponentLogger().warn("{} gửi quá nhiều phản hồi lỗi, bỏ qua các gói còn lại trong vòng này.", player.getName());
        }
        boolean sameAsLastNotified = reason == session.lastNotifiedInvalidReason;
        boolean underCap = session.invalidNotificationCount < MAX_INVALID_NOTIFICATIONS_PER_SESSION;
        if (!sameAsLastNotified && underCap && plugin.settings().notifyMissingMod()) {
            session.lastNotifiedInvalidReason = reason;
            session.invalidNotificationCount++;
            notifier.alertText(player.getName() + " gửi handshake không hợp lệ: " + describe(reason));
        }
    }

    private void onJoinTimeout(UUID id) {
        Session session = sessions.get(id);
        if (session == null || session.verifiedOnce || session.bypassActive) {
            return;
        }
        Player player = Bukkit.getPlayer(id);
        if (player == null || !player.isOnline()) {
            sessions.remove(id);
            return;
        }
        if (player.hasPermission(LegendaryAddonPlugin.PERM_BYPASS)) {
            session.bypassActive = true;
            return;
        }
        Settings settings = plugin.settings();
        boolean invalid = session.lastFailure != null;
        if (settings.kickIfMissingMod()) {
            player.kick(invalid ? settings.kickInvalidMessage() : settings.kickMissingMessage());
        }
        if (settings.notifyMissingMod() && !session.missingNotified) {
            session.missingNotified = true;
            String reason = invalid ? "handshake lỗi (" + describe(session.lastFailure) + ")" : "không có mod LegendaryMod";
            notifier.alertText(player.getName() + " " + reason + (settings.kickIfMissingMod() ? " và đã bị kick." : "."));
        }
    }

    private static String describe(FailureReason reason) {
        return switch (reason) {
            case MALFORMED -> "dữ liệu sai định dạng";
            case VERSION_MISMATCH -> "mod sai phiên bản protocol (cần protocol " + HandshakeCodec.PROTOCOL_VERSION + ")";
            case DECRYPTION_FAILED -> "giải mã thất bại - không khớp khóa phiên hoặc gói bị sửa";
            case UNKNOWN_CHALLENGE -> "phản hồi cho một challenge khác (cũ hoặc bị giả mạo)";
            case OVERSIZED_PAYLOAD -> "dữ liệu vượt giới hạn kích thước (có thể là zip bomb)";
        };
    }

    public PlayerReport getReport(UUID id) {
        return reports.get(id);
    }

    public void remove(UUID id) {
        Session session = sessions.remove(id);
        if (session != null) {
            session.cancelAll();
        }
        reports.remove(id);
        registry.remove(id);
    }

    public void shutdown() {
        for (Session session : sessions.values()) {
            session.cancelAll();
        }
        sessions.clear();
        reports.clear();
        registry.clear();
    }
}
