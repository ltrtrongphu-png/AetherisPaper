package com.legendary.addon;

import com.legendary.addon.AllowlistManager.Verdict;
import com.legendary.addon.AllowlistManager.Violation;
import com.legendary.addon.HandshakeCodec.ModEntry;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/** Gửi cảnh báo cho staff (quyền legendary.addon.notify), console và file log. Chỉ gọi từ main thread. */
public final class StaffNotifier {

    private final LegendaryAddonPlugin plugin;
    private final Path logFile;
    private static final long MAX_LOG_BYTES = 5L * 1024 * 1024;
    private final Object logLock = new Object();
    private final Queue<String> logQueue = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean logDrainScheduled = new AtomicBoolean();

    public StaffNotifier(LegendaryAddonPlugin plugin) {
        this.plugin = plugin;
        this.logFile = plugin.getDataFolder().toPath().resolve("flagged-mods.log");
    }

    /** Báo staff danh sách mod chưa được duyệt của một người chơi. Không kick. */
    public void alertViolations(String playerName, UUID playerId, String modVersion, List<Violation> violations) {
        Settings settings = plugin.settings();
        List<Component> lines = new ArrayList<>();
        lines.add(settings.prefix()
                .append(Component.text(playerName, NamedTextColor.YELLOW))
                .append(Component.text(" có " + violations.size() + " mod chưa được duyệt (LegendaryPlugin Add-on " + modVersion + "):",
                        NamedTextColor.GRAY)));

        int shown = 0;
        for (Violation violation : violations) {
            if (shown >= settings.maxListedMods()) {
                break;
            }
            ModEntry entry = violation.entry();
            boolean noHash = entry.sha256Hex().isEmpty();
            Component tag = violation.verdict() == Verdict.UNKNOWN_MOD
                    ? Component.text("mod lạ", NamedTextColor.RED)
                    : Component.text("hash lạ", NamedTextColor.GOLD);
            Component hover = Component.text("SHA-256: " + (noHash ? "(không có)" : entry.sha256Hex())
                    + "\nBấm để điền sẵn lệnh /legendary allow", NamedTextColor.GRAY);
            String suggestion = "/legendary allow " + entry.modId() + " " + (noHash ? "*" : entry.sha256Hex());

            lines.add(Component.text(" • ", NamedTextColor.DARK_GRAY)
                    .append(Component.text(entry.modId(), NamedTextColor.WHITE))
                    .append(Component.text(" " + entry.version() + " ", NamedTextColor.DARK_GRAY))
                    .append(Component.text("[", NamedTextColor.GRAY))
                    .append(tag)
                    .append(Component.text("]", NamedTextColor.GRAY))
                    .hoverEvent(HoverEvent.showText(hover))
                    .clickEvent(ClickEvent.suggestCommand(suggestion)));
            shown++;
        }
        if (violations.size() > shown) {
            lines.add(Component.text(" … và " + (violations.size() - shown) + " mod khác. Dùng /legendary info " + playerName,
                    NamedTextColor.GRAY));
        }
        broadcast(Component.join(JoinConfiguration.newlines(), lines));

        if (settings.logToFile()) {
            writeLog(playerName, playerId, modVersion, violations);
        }
    }

    /** Thông báo văn bản thường cho staff (ví dụ người chơi không có mod). */
    public void alertText(String text) {
        broadcast(plugin.settings().prefix().append(Component.text(text, NamedTextColor.GRAY)));
    }

    private void broadcast(Component message) {
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (online.hasPermission(LegendaryAddonPlugin.PERM_NOTIFY)) {
                online.sendMessage(message);
            }
        }
        if (plugin.settings().notifyConsole()) {
            Bukkit.getConsoleSender().sendMessage(message);
        }
    }

    private void writeLog(String playerName, UUID playerId, String modVersion, List<Violation> violations) {
        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        StringBuilder sb = new StringBuilder();
        for (Violation violation : violations) {
            ModEntry entry = violation.entry();
            sb.append(timestamp).append(" | ").append(playerName).append(" | ").append(playerId)
                    .append(" | legendarymod=").append(modVersion)
                    .append(" | ").append(violation.verdict())
                    .append(" | ").append(entry.modId())
                    .append(" | ").append(entry.version())
                    .append(" | ").append(entry.sha256Hex().isEmpty() ? "-" : entry.sha256Hex())
                    .append('\n');
        }
        logQueue.add(sb.toString());
        scheduleLogDrain();
    }

    /** Chỉ giữ tối đa một tác vụ ghi log bất đồng bộ đang chờ/chạy. */
    private void scheduleLogDrain() {
        if (!plugin.isEnabled()) {
            drainLog();
            return;
        }
        if (!logDrainScheduled.compareAndSet(false, true)) {
            return;
        }
        try {
            Bukkit.getAsyncScheduler().runNow(plugin, task -> {
                try {
                    drainLog();
                } finally {
                    logDrainScheduled.set(false);
                    // Covers a log arriving after the current drain observed an empty queue.
                    if (!logQueue.isEmpty() && plugin.isEnabled()) {
                        scheduleLogDrain();
                    }
                }
            });
        } catch (RuntimeException ex) {
            logDrainScheduled.set(false);
            // Preserve queued audit data if shutdown races task submission.
            drainLog();
        }
    }

    /** Ghi đồng bộ các dòng log còn chờ. Chỉ gọi trong onDisable. */
    public void flushBlocking() {
        drainLog();
    }

    private void drainLog() {
        synchronized (logLock) {
            StringBuilder batch = new StringBuilder();
            String chunk;
            while ((chunk = logQueue.poll()) != null) {
                batch.append(chunk);
            }
            if (batch.length() == 0) {
                return;
            }
            try {
                Files.createDirectories(logFile.getParent());
                if (Files.exists(logFile) && Files.size(logFile) > MAX_LOG_BYTES) {
                    Files.move(logFile, logFile.resolveSibling("flagged-mods.log.old"), StandardCopyOption.REPLACE_EXISTING);
                }
                Files.writeString(logFile, batch.toString(), StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException ex) {
                plugin.getComponentLogger().error("Không ghi được flagged-mods.log", ex);
            }
        }
    }
}
