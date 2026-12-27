package com.legendary.addon;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.UUID;

/**
 * Cổng xác minh: trong lúc người chơi còn PENDING (chưa có báo cáo hợp lệ), chặn các thao tác tương tác với thế giới.
 * Nguyên tắc FAIL-CLOSED: bất kỳ ngoại lệ nào trong quá trình quyết định đều dẫn tới HỦY sự kiện, không bao giờ cho qua.
 * Ưu tiên HIGHEST và không bỏ qua sự kiện đã bị hủy, để quyết định của cổng là một trong những quyết định cuối.
 * (Plugin khác dùng MONITOR không đổi được kết quả; plugin khác bỏ hủy ở HIGHEST cùng lúc là rủi ro đã ghi trong README.)
 */
public final class VerificationGateListener implements Listener {

    private final LegendaryAddonPlugin plugin;
    private final HandshakeService service;
    private final MessageCooldown cooldown = new MessageCooldown();

    public VerificationGateListener(LegendaryAddonPlugin plugin, HandshakeService service) {
        this.plugin = plugin;
        this.service = service;
    }

    /** true nếu sự kiện đã bị hủy bởi cổng. Mọi ngoại lệ -> hủy (fail-closed). */
    private boolean block(Player player, Cancellable event, boolean notify) {
        try {
            if (!service.isRestricted(player)) {
                return false;
            }
        } catch (RuntimeException ex) {
            plugin.getComponentLogger().error("Cổng xác minh gặp lỗi, hủy thao tác của {} để an toàn.", player.getName(), ex);
        }
        event.setCancelled(true);
        if (notify) {
            tellPending(player);
        }
        return true;
    }

    private void tellPending(Player player) {
        try {
            long intervalMillis = plugin.settings().gateMessageCooldownSeconds() * 1000L;
            if (cooldown.tryAcquire(player.getUniqueId(), System.currentTimeMillis(), intervalMillis)) {
                player.sendMessage(plugin.settings().prefix().append(plugin.settings().gatePendingMessage()));
            }
        } catch (RuntimeException ex) {
            plugin.getComponentLogger().warn("Không gửi được thông báo cổng xác minh cho {}: {}", player.getName(), ex.toString());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteract(PlayerInteractEvent event) {
        block(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        block(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player) {
            block(player, event, true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBlockBreak(BlockBreakEvent event) {
        block(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBlockPlace(BlockPlaceEvent event) {
        block(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrop(PlayerDropItemEvent event) {
        block(event.getPlayer(), event, true);
    }

    /** Nhặt đồ chỉ chặn im lặng (không nhắn): người chơi đi ngang vật phẩm sẽ gây spam nếu nhắn mỗi lần. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player) {
            block(player, event, false);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        cooldown.remove(id);
    }

    public void shutdown() {
        cooldown.clear();
    }
}
