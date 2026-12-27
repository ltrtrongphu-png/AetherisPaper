package com.legendary.addon;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Trạng thái xác minh của từng người chơi cho "cổng xác minh" (verification gate). Thuần JDK, không Bukkit.
 *
 * Hai trạng thái lưu trữ: PENDING (chưa có báo cáo hợp lệ) và VERIFIED (đã có ít nhất một báo cáo hợp lệ,
 * KHÔNG phụ thuộc allowlist: mod lạ vẫn chỉ báo staff chứ không bị chặn thao tác). Trạng thái thứ ba BYPASS
 * (quyền legendary.addon.bypass.handshake) được tính ĐỘNG lúc kiểm tra trong {@link #isRestricted}, nên cấp/thu
 * quyền giữa phiên có hiệu lực ngay mà không cần vào lại.
 *
 * Nguyên tắc FAIL-CLOSED: người chơi chưa từng được đăng ký (không có trong bảng) được coi là PENDING.
 */
public final class VerificationRegistry {

    public enum State { PENDING, VERIFIED }

    private final Map<UUID, State> states = new ConcurrentHashMap<>();

    public void markPending(UUID id) {
        states.put(id, State.PENDING);
    }

    public void markVerified(UUID id) {
        states.put(id, State.VERIFIED);
    }

    public State state(UUID id) {
        return states.getOrDefault(id, State.PENDING);
    }

    public boolean isVerified(UUID id) {
        return state(id) == State.VERIFIED;
    }

    public void remove(UUID id) {
        states.remove(id);
    }

    public void clear() {
        states.clear();
    }

    public int size() {
        return states.size();
    }

    /**
     * Quyết định chặn thao tác hay không. Không bị chặn khi: cổng tắt, hoặc có quyền bypass, hoặc đã VERIFIED.
     * Mọi trường hợp còn lại (kể cả chưa đăng ký) bị chặn.
     */
    public boolean isRestricted(UUID id, boolean gateEnabled, boolean hasBypassPermission) {
        if (!gateEnabled || hasBypassPermission) {
            return false;
        }
        return state(id) != State.VERIFIED;
    }
}
