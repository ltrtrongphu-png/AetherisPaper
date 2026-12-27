package com.legendary.addon;

import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * Giữ ContainerGuardManager luôn khớp với thế giới thật: đăng ký container mới được đặt, và dọn
 * trạng thái khi một container biến mất (bị đào, bị nổ). Phá bằng cách khác (piston đẩy đi, dung
 * nham/băng tan làm lộ ra...) KHÔNG được xử lý riêng ở bản này - xem giới hạn trong README.
 */
public final class BlockGuardListener implements Listener {

    private final ContainerGuardManager containerGuard;

    public BlockGuardListener(ContainerGuardManager containerGuard) {
        this.containerGuard = containerGuard;
    }

    @EventHandler
    public void onPlace(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        containerGuard.onPlace(event.getPlayer(), block.getLocation(), block.getBlockData());
    }

    @EventHandler
    public void onBreak(BlockBreakEvent event) {
        containerGuard.onRemove(event.getBlock().getLocation());
    }

    /**
     * MONITOR + kiểm tra isCancelled(): chỉ cập nhật trạng thái theo dõi khi chắc chắn khối đã THẬT
     * SỰ di chuyển (không bị plugin khác hủy sau khi LegendaryPlugin Add-on xử lý), tránh theo dõi sai vị trí.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (event.isCancelled()) {
            return;
        }
        containerGuard.onPistonMove(movesFor(event.getBlocks(), event.getDirection()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (event.isCancelled()) {
            return;
        }
        containerGuard.onPistonMove(movesFor(event.getBlocks(), event.getDirection()));
    }

    private static List<Location[]> movesFor(List<Block> blocks, BlockFace direction) {
        List<Location[]> moves = new ArrayList<>(blocks.size());
        for (Block block : blocks) {
            Location from = block.getLocation();
            Location to = from.clone().add(direction.getModX(), direction.getModY(), direction.getModZ());
            moves.add(new Location[]{from, to});
        }
        return moves;
    }

    @EventHandler
    public void onBlockExplode(BlockExplodeEvent event) {
        removeAll(event.blockList());
    }

    @EventHandler
    public void onEntityExplode(EntityExplodeEvent event) {
        removeAll(event.blockList());
    }

    private void removeAll(List<Block> blocks) {
        for (Block block : blocks) {
            containerGuard.onRemove(block.getLocation());
        }
    }
}
