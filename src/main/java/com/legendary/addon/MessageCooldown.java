package com.legendary.addon;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Giới hạn tần suất gửi thông báo cho từng người chơi (tránh spam chat khi họ bấm liên tục). Thuần JDK. */
public final class MessageCooldown {

    private final Map<UUID, Long> last = new ConcurrentHashMap<>();

    /** true nếu được phép gửi ngay bây giờ (và ghi nhận lần gửi). Không gửi thì không đổi trạng thái. */
    public boolean tryAcquire(UUID id, long nowMillis, long intervalMillis) {
        boolean[] allowed = {false};
        last.compute(id, (key, previous) -> {
            if (previous == null || nowMillis - previous >= intervalMillis || nowMillis < previous) {
                allowed[0] = true;
                return nowMillis;
            }
            return previous;
        });
        return allowed[0];
    }

    public void remove(UUID id) {
        last.remove(id);
    }

    public void clear() {
        last.clear();
    }
}
