package com.legendary.addon;

import com.legendary.addon.AllowlistManager.Verdict;
import com.legendary.addon.AllowlistManager.Violation;
import com.legendary.addon.HandshakeCodec.ModEntry;
import com.legendary.addon.HandshakeService.PlayerReport;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * /legendary <reload|info|allow|disallow|allowall|list|guard-status|exportkey>, đăng ký bằng Brigadier của Paper
 * qua LifecycleEvents.COMMANDS (xem LegendaryAddonPlugin). KHÔNG dùng CommandMap/getKnownCommands nữa: Paper tự dọn
 * lệnh Brigadier khi plugin tắt và khi reload lệnh. Gợi ý Tab (suggests) và quyền (requires) nằm ngay trong cây lệnh.
 */
public final class LegendaryCommand {

    public static final List<String> ALIASES = List.of("lg", "laddon", "modguard");
    private static final int MAX_LIST_LINES = 60;
    private static final int MAX_INFO_LINES = 40;

    private final LegendaryAddonPlugin plugin;
    private final HandshakeService service;
    private final AllowlistManager allowlist;
    private final ContainerGuardManager containerGuard;

    public LegendaryCommand(LegendaryAddonPlugin plugin, HandshakeService service, AllowlistManager allowlist,
                            ContainerGuardManager containerGuard) {
        this.plugin = plugin;
        this.service = service;
        this.allowlist = allowlist;
        this.containerGuard = containerGuard;
    }

    private static CommandSender sender(CommandContext<CommandSourceStack> ctx) {
        return ctx.getSource().getSender();
    }

    private static boolean isAdmin(CommandSourceStack source) {
        return source.getSender().hasPermission(LegendaryAddonPlugin.PERM_ADMIN);
    }

    /** Dựng cây lệnh. Mọi nhánh con đều kế thừa điều kiện quyền legendary.addon.admin từ gốc. */
    public LiteralCommandNode<CommandSourceStack> build() {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("legendary")
                .requires(LegendaryCommand::isAdmin)
                .executes(ctx -> {
                    sendUsage(sender(ctx));
                    return Command.SINGLE_SUCCESS;
                });
        root.then(Commands.literal("reload").executes(ctx -> {
            reload(sender(ctx));
            return Command.SINGLE_SUCCESS;
        }));
        root.then(Commands.literal("info")
                .then(Commands.argument("player", StringArgumentType.word())
                        .suggests(this::suggestOnlinePlayers)
                        .executes(ctx -> {
                            info(sender(ctx), StringArgumentType.getString(ctx, "player"));
                            return Command.SINGLE_SUCCESS;
                        })));
        root.then(Commands.literal("allow")
                .then(Commands.argument("modid", StringArgumentType.word())
                        .then(Commands.argument("hash", StringArgumentType.word())
                                .suggests((ctx, builder) -> suggest(List.of("*"), builder))
                                .executes(ctx -> {
                                    allow(sender(ctx), StringArgumentType.getString(ctx, "modid"),
                                            StringArgumentType.getString(ctx, "hash"));
                                    return Command.SINGLE_SUCCESS;
                                }))));
        root.then(Commands.literal("disallow")
                .then(Commands.argument("modid", StringArgumentType.word())
                        .suggests((ctx, builder) -> suggest(List.copyOf(allowlist.snapshot().keySet()), builder))
                        .executes(ctx -> {
                            disallow(sender(ctx), StringArgumentType.getString(ctx, "modid"), null);
                            return Command.SINGLE_SUCCESS;
                        })
                        .then(Commands.argument("hash", StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    Set<String> hashes = allowlist.snapshot()
                                            .get(StringArgumentType.getString(ctx, "modid").toLowerCase(Locale.ROOT));
                                    return suggest(hashes == null ? List.of() : List.copyOf(hashes), builder);
                                })
                                .executes(ctx -> {
                                    disallow(sender(ctx), StringArgumentType.getString(ctx, "modid"),
                                            StringArgumentType.getString(ctx, "hash"));
                                    return Command.SINGLE_SUCCESS;
                                }))));
        root.then(Commands.literal("allowall")
                .then(Commands.argument("player", StringArgumentType.word())
                        .suggests(this::suggestOnlinePlayers)
                        .executes(ctx -> {
                            allowAll(sender(ctx), StringArgumentType.getString(ctx, "player"));
                            return Command.SINGLE_SUCCESS;
                        })));
        root.then(Commands.literal("list")
                .executes(ctx -> {
                    list(sender(ctx), null);
                    return Command.SINGLE_SUCCESS;
                })
                .then(Commands.argument("modid", StringArgumentType.word())
                        .suggests((ctx, builder) -> suggest(List.copyOf(allowlist.snapshot().keySet()), builder))
                        .executes(ctx -> {
                            list(sender(ctx), StringArgumentType.getString(ctx, "modid"));
                            return Command.SINGLE_SUCCESS;
                        })));
        root.then(Commands.literal("guard-status").executes(ctx -> {
            guardStatus(sender(ctx));
            return Command.SINGLE_SUCCESS;
        }));
        root.then(Commands.literal("antiesp").executes(ctx -> {
            antiEspStatus(sender(ctx));
            return Command.SINGLE_SUCCESS;
        }));
        root.then(Commands.literal("packets")
                .then(Commands.argument("player", StringArgumentType.word())
                        .suggests(this::suggestOnlinePlayers)
                        .executes(ctx -> {
                            packetStats(sender(ctx), StringArgumentType.getString(ctx, "player"));
                            return Command.SINGLE_SUCCESS;
                        })));
        root.then(Commands.literal("exportkey").executes(ctx -> {
            exportKey(sender(ctx));
            return Command.SINGLE_SUCCESS;
        }));
        return root.build();
    }

    private CompletableFuture<Suggestions> suggestOnlinePlayers(CommandContext<CommandSourceStack> ctx, SuggestionsBuilder builder) {
        List<String> names = Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
        return suggest(names, builder);
    }

    private static CompletableFuture<Suggestions> suggest(List<String> options, SuggestionsBuilder builder) {
        String prefix = builder.getRemainingLowerCase();
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                builder.suggest(option);
            }
        }
        return builder.buildFuture();
    }

    private void sendUsage(CommandSender sender) {
        sender.sendMessage(Component.text("LegendaryPlugin Add-on - các lệnh:", NamedTextColor.GOLD));
        sender.sendMessage(Component.text("/legendary reload", NamedTextColor.YELLOW)
                .append(Component.text(" - nạp lại config.yml và allowlist.yml", NamedTextColor.GRAY)));
        sender.sendMessage(Component.text("/legendary info <người chơi>", NamedTextColor.YELLOW)
                .append(Component.text(" - xem mod chưa được duyệt của người đang online", NamedTextColor.GRAY)));
        sender.sendMessage(Component.text("/legendary allow <modid> <sha256|*>", NamedTextColor.YELLOW)
                .append(Component.text(" - duyệt một mod", NamedTextColor.GRAY)));
        sender.sendMessage(Component.text("/legendary disallow <modid> [sha256|*]", NamedTextColor.YELLOW)
                .append(Component.text(" - gỡ duyệt (bỏ trống hash để gỡ cả modid)", NamedTextColor.GRAY)));
        sender.sendMessage(Component.text("/legendary allowall <người chơi>", NamedTextColor.YELLOW)
                .append(Component.text(" - duyệt toàn bộ mod người đó đang dùng", NamedTextColor.GRAY)));
        sender.sendMessage(Component.text("/legendary list [modid]", NamedTextColor.YELLOW)
                .append(Component.text(" - xem allowlist hiện tại", NamedTextColor.GRAY)));
        sender.sendMessage(Component.text("/legendary guard-status", NamedTextColor.YELLOW)
                .append(Component.text(" - xem tình trạng tính năng giấu rương/thùng (container-guard)", NamedTextColor.GRAY)));
        sender.sendMessage(Component.text("/legendary antiesp", NamedTextColor.YELLOW)
                .append(Component.text(" - trạng thái Raytrace AntiESP và packet diagnostics", NamedTextColor.GRAY)));
        sender.sendMessage(Component.text("/legendary packets <người chơi>", NamedTextColor.YELLOW)
                .append(Component.text(" - thống kê packet outbound đã quan sát", NamedTextColor.GRAY)));
        sender.sendMessage(Component.text("/legendary exportkey", NamedTextColor.YELLOW)
                .append(Component.text(" - in Ed25519 public key để dán vào mod LegendaryMod", NamedTextColor.GRAY)));
    }

    private void disallow(CommandSender sender, String rawModId, String rawHash) {
        String modId = rawModId.toLowerCase(Locale.ROOT);
        String hash = rawHash == null ? null : rawHash.toLowerCase(Locale.ROOT);
        if (hash != null && !hash.equals("*") && !AllowlistManager.HASH_PATTERN.matcher(hash).matches()) {
            sender.sendMessage(Component.text("Hash phải là SHA-256 gồm 64 ký tự hex hoặc dấu *.", NamedTextColor.RED));
            return;
        }
        if (allowlist.disallow(modId, hash)) {
            sender.sendMessage(Component.text("Đã gỡ " + modId + (hash == null ? " (toàn bộ)" : " (" + hash + ")") + " khỏi allowlist.",
                    NamedTextColor.GREEN));
        } else {
            sender.sendMessage(Component.text(modId + " không có mục nào khớp để gỡ.", NamedTextColor.YELLOW));
        }
    }

    private void list(CommandSender sender, String modIdFilter) {
        Map<String, Set<String>> snapshot = allowlist.snapshot();
        if (modIdFilter != null) {
            Set<String> hashes = snapshot.get(modIdFilter.toLowerCase(Locale.ROOT));
            if (hashes == null) {
                sender.sendMessage(Component.text(modIdFilter + " chưa được duyệt.", NamedTextColor.YELLOW));
                return;
            }
            sender.sendMessage(Component.text(modIdFilter.toLowerCase(Locale.ROOT) + ": " + String.join(", ", hashes), NamedTextColor.GOLD));
            return;
        }
        if (snapshot.isEmpty()) {
            sender.sendMessage(Component.text("Allowlist đang trống.", NamedTextColor.YELLOW));
            return;
        }
        sender.sendMessage(Component.text("Allowlist (" + snapshot.size() + " modid):", NamedTextColor.GOLD));
        int shown = 0;
        for (Map.Entry<String, Set<String>> entry : snapshot.entrySet()) {
            if (shown >= MAX_LIST_LINES) {
                sender.sendMessage(Component.text(" … và " + (snapshot.size() - shown) + " modid khác. Dùng /legendary list <modid>.",
                        NamedTextColor.GRAY));
                break;
            }
            sender.sendMessage(Component.text(" • " + entry.getKey() + ": ", NamedTextColor.WHITE)
                    .append(Component.text(String.join(", ", entry.getValue()), NamedTextColor.DARK_GRAY)));
            shown++;
        }
    }

    private void guardStatus(CommandSender sender) {
        sender.sendMessage(Component.text("ContainerGuard: " + containerGuard.statusSummary(), NamedTextColor.GOLD));
    }

    private void antiEspStatus(CommandSender sender) {
        RaytraceBridge raytrace = plugin.raytrace();
        PacketEventsBridge packetEvents = plugin.packetEvents();
        sender.sendMessage(Component.text("AntiESP / packet diagnostics:", NamedTextColor.GOLD));
        sender.sendMessage(Component.text("Raytrace: " + (raytrace == null ? "NOT INITIALIZED" : raytrace.statusSummary()),
                NamedTextColor.WHITE));
        sender.sendMessage(Component.text("PacketEvents: " + (packetEvents == null ? "NOT INITIALIZED" : packetEvents.statusSummary()),
                NamedTextColor.WHITE));
        if (sender instanceof Player player && raytrace != null) {
            sender.sendMessage(Component.text("World " + player.getWorld().getName() + " protected by Raytrace: "
                    + raytrace.isWorldProtected(player.getWorld()), NamedTextColor.GRAY));
        }
        sender.sendMessage(Component.text("Fallback: " + containerGuard.statusSummary(), NamedTextColor.GRAY));
        sender.sendMessage(Component.text("Packet counts are observational only; they do not prove that every secret block/entity was filtered.",
                NamedTextColor.YELLOW));
    }

    private void packetStats(CommandSender sender, String playerName) {
        Player target = Bukkit.getPlayerExact(playerName);
        if (target == null || !target.isOnline()) {
            sender.sendMessage(Component.text("Người chơi không online: " + playerName, NamedTextColor.RED));
            return;
        }
        PacketEventsBridge packets = plugin.packetEvents();
        if (packets == null || !packets.statusSummary().contains("monitor active")) {
            sender.sendMessage(Component.text("PacketEvents monitor chưa hoạt động: "
                    + (packets == null ? "chưa khởi tạo" : packets.statusSummary()), NamedTextColor.YELLOW));
            return;
        }
        PacketMetrics.Snapshot stats = packets.snapshot(target.getUniqueId());
        sender.sendMessage(Component.text("Packet outbound đã quan sát của " + target.getName() + ":", NamedTextColor.GOLD));
        sender.sendMessage(Component.text("Chunk: " + stats.chunks()
                + " | Block update: " + stats.blockUpdates()
                + " | Block entity/NBT: " + stats.blockEntities(), NamedTextColor.WHITE));
        sender.sendMessage(Component.text("Entity spawn: " + stats.entitySpawns()
                + " | Entity state: " + stats.entityState()
                + " | Âm thanh/particle/event: " + stats.hiddenActivity(), NamedTextColor.WHITE));
        sender.sendMessage(Component.text("Tổng packet thuộc nhóm theo dõi: " + stats.totalTracked()
                + ". Đây là bộ đếm chẩn đoán, không phải bằng chứng packet đã bị mask.", NamedTextColor.GRAY));
    }

    /** In dòng Trust Anchor {@code keyId:base64} (CHỈ khóa công khai) để dán vào legendary-trustanchor.txt của mod. */
    private void exportKey(CommandSender sender) {
        sender.sendMessage(Component.text("Dòng Trust Anchor (Ed25519 public key, định dạng keyId:base64):", NamedTextColor.GOLD));
        sender.sendMessage(Component.text(service.identity().trustAnchorLine(), NamedTextColor.WHITE));
        sender.sendMessage(Component.text("Dán nguyên dòng trên vào src/main/resources/legendary-trustanchor.txt của mod LegendaryMod rồi build lại. "
                + "Đây là khóa công khai; KHÔNG bao giờ chia sẻ tệp server_<keyId>_private.key.", NamedTextColor.GRAY));
    }

    private void reload(CommandSender sender) {
        plugin.reloadSettingsAsync(settingsError -> {
            if (settingsError != null) {
                sender.sendMessage(Component.text("Reload thất bại - config.yml lỗi: " + settingsError
                        + ". Cấu hình cũ được giữ nguyên.", NamedTextColor.RED));
                return;
            }
            allowlist.reloadAsync(ok -> {
                if (ok) {
                    sender.sendMessage(Component.text("Đã nạp lại config.yml và allowlist.yml ("
                            + allowlist.modCount() + " modid).", NamedTextColor.GREEN));
                } else {
                    sender.sendMessage(Component.text("Nạp allowlist.yml thất bại, xem console. Danh sách cũ được giữ nguyên.",
                            NamedTextColor.RED));
                }
            });
        });
    }

    private void info(CommandSender sender, String playerName) {
        Player target = Bukkit.getPlayerExact(playerName);
        if (target == null || !target.isOnline()) {
            sender.sendMessage(Component.text("Người chơi không online: " + playerName, NamedTextColor.RED));
            return;
        }
        PlayerReport report = service.getReport(target.getUniqueId());
        if (report == null) {
            sender.sendMessage(Component.text(target.getName() + " chưa có báo cáo mod (chưa cài mod hoặc chưa handshake xong).",
                    NamedTextColor.YELLOW));
            return;
        }
        List<Violation> violations = allowlist.evaluate(report.entries());
        sender.sendMessage(Component.text(target.getName() + " [" + (service.isRestricted(target) ? "PENDING" : "VERIFIED/BYPASS") + "]: "
                + report.entries().size() + " mod, "
                + violations.size() + " chưa được duyệt (LegendaryPlugin Add-on " + report.modVersion() + ")", NamedTextColor.GOLD));
        int shown = 0;
        for (Violation violation : violations) {
            if (shown >= MAX_INFO_LINES) {
                sender.sendMessage(Component.text(" … và " + (violations.size() - shown) + " mod khác.", NamedTextColor.GRAY));
                break;
            }
            ModEntry entry = violation.entry();
            String hash = entry.sha256Hex().isEmpty() ? "(không có)" : entry.sha256Hex();
            sender.sendMessage(Component.text(" • " + entry.modId() + " " + entry.version() + " ", NamedTextColor.WHITE)
                    .append(Component.text(violation.verdict() == Verdict.UNKNOWN_MOD ? "[mod lạ] " : "[hash lạ] ",
                            violation.verdict() == Verdict.UNKNOWN_MOD ? NamedTextColor.RED : NamedTextColor.GOLD))
                    .append(Component.text(hash, NamedTextColor.DARK_GRAY)));
            shown++;
        }
    }

    private void allow(CommandSender sender, String rawModId, String rawHash) {
        String modId = rawModId.toLowerCase(Locale.ROOT);
        String hash = rawHash.toLowerCase(Locale.ROOT);
        if (!HandshakeCodec.MOD_ID_PATTERN.matcher(modId).matches()) {
            sender.sendMessage(Component.text("modid không hợp lệ (chỉ gồm chữ, số, '_' và '-', tối đa 64 ký tự).",
                    NamedTextColor.RED));
            return;
        }
        if (!hash.equals("*") && !AllowlistManager.HASH_PATTERN.matcher(hash).matches()) {
            sender.sendMessage(Component.text("Hash phải là SHA-256 gồm 64 ký tự hex hoặc dấu *.", NamedTextColor.RED));
            return;
        }
        if (allowlist.allow(modId, hash)) {
            sender.sendMessage(Component.text("Đã duyệt " + modId + " (" + (hash.equals("*") ? "mọi hash" : "hash " + hash) + ").",
                    NamedTextColor.GREEN));
        } else {
            sender.sendMessage(Component.text(modId + " đã có trong allowlist với hash này.", NamedTextColor.YELLOW));
        }
    }

    private void allowAll(CommandSender sender, String playerName) {
        Player target = Bukkit.getPlayerExact(playerName);
        if (target == null || !target.isOnline()) {
            sender.sendMessage(Component.text("Người chơi không online: " + playerName, NamedTextColor.RED));
            return;
        }
        PlayerReport report = service.getReport(target.getUniqueId());
        if (report == null) {
            sender.sendMessage(Component.text(target.getName() + " chưa có báo cáo mod để duyệt.", NamedTextColor.YELLOW));
            return;
        }
        int added = allowlist.allowAll(report.entries());
        sender.sendMessage(Component.text("Đã duyệt " + added + " mục mới từ bộ mod của " + target.getName()
                + " (tổng " + report.entries().size() + " mod).", NamedTextColor.GREEN));
    }
}
