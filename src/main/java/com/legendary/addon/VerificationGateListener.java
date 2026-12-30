package com.legendary.addon;

import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityMountEvent;
import org.bukkit.event.entity.PlayerLeashEntityEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerBedEnterEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketEntityEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerHarvestBlockEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerShearEntityEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerUnleashEntityEvent;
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

    /** Inventory clicks include shift-click, number-key swaps and slot actions in an already-open GUI. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            block(player, event, true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            block(player, event, true);
        }
    }

    /** Direct melee, sweep and projectile damage are all blocked while the attacker is PENDING. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onEntityDamage(EntityDamageByEntityEvent event) {
        Player attacker = null;
        if (event.getDamager() instanceof Player player) {
            attacker = player;
        } else if (event.getDamager() instanceof Projectile projectile
                && projectile.getShooter() instanceof Player player) {
            attacker = player;
        }
        if (attacker != null) {
            block(attacker, event, true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onProjectileLaunch(ProjectileLaunchEvent event) {
        if (event.getEntity().getShooter() instanceof Player player) {
            block(player, event, true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onMount(EntityMountEvent event) {
        if (event.getEntity() instanceof Player player) {
            block(player, event, true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        block(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBucketFill(PlayerBucketFillEvent event) {
        block(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBucketEntity(PlayerBucketEntityEvent event) {
        block(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onFish(PlayerFishEvent event) {
        block(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onShearEntity(PlayerShearEntityEvent event) {
        block(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onLeashEntity(PlayerLeashEntityEvent event) {
        block(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onUnleashEntity(PlayerUnleashEntityEvent event) {
        block(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBedEnter(PlayerBedEnterEvent event) {
        block(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onHarvestBlock(PlayerHarvestBlockEvent event) {
        block(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onItemConsume(PlayerItemConsumeEvent event) {
        block(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        block(event.getPlayer(), event, true);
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
