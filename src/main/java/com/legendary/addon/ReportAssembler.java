package com.legendary.addon;

import com.legendary.addon.HandshakeCodec.ChunkHeader;
import com.legendary.addon.HandshakeCodec.FailureReason;
import com.legendary.addon.HandshakeCodec.HandshakeException;
import com.legendary.addon.HandshakeCodec.OutgoingChallenge;
import com.legendary.addon.HandshakeCodec.ReportContents;

import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * Ghép các chunk của MỘT vòng challenge. Lớp thuần JDK (không Bukkit) nên test độc lập.
 *
 * Quy tắc (PROTOCOL-CONTRACT A.4-A.6): mọi chunk phải cùng keyId, challengeId, clientEphemeral, clientNonce
 * và totalChunks; totalChunks <= maxChunks của challenge; không trùng chỉ số; TỔNG dung lượng các gói đã nhận
 * không vượt 384 KiB. Gói không hợp lệ KHÔNG làm thay đổi trạng thái (kiểm tra xong mới ghi nhận).
 *
 * Phân luồng: {@link #accept} nhẹ (không mật mã), gọi ở luồng nhận gói. Phần nặng (X25519, AES-GCM, inflate, parse)
 * nằm ở {@link #decode}, một hàm tĩnh không đụng trạng thái nên chạy được trên luồng bất đồng bộ.
 */
public final class ReportAssembler {

    public enum Progress { NEED_MORE, COMPLETE }

    private final OutgoingChallenge challenge;
    private ChunkHeader[] slots;
    private int expectedTotal = -1;
    private int received;
    private long totalBytes;
    private boolean sealed;
    private byte[] clientEphemeralRaw;
    private byte[] clientNonce;

    public ReportAssembler(OutgoingChallenge challenge) {
        this.challenge = challenge;
    }

    public synchronized Progress accept(byte[] packet) throws HandshakeException {
        if (sealed) {
            throw new HandshakeException(FailureReason.MALFORMED, "vòng đã nhận đủ chunk, gói này là thừa");
        }
        ChunkHeader header = HandshakeCodec.decodeChunkHeader(packet);
        if (totalBytes + packet.length > HandshakeCodec.MAX_TOTAL_CIPHERTEXT_BYTES) {
            throw new HandshakeException(FailureReason.OVERSIZED_PAYLOAD,
                    "tổng dung lượng một vòng vượt " + HandshakeCodec.MAX_TOTAL_CIPHERTEXT_BYTES + " byte");
        }
        if (header.keyId() != challenge.keyId()) {
            throw new HandshakeException(FailureReason.UNKNOWN_CHALLENGE, "keyId không khớp vòng hiện tại");
        }
        if (!MessageDigest.isEqual(header.challengeId(), challenge.challengeId())) {
            throw new HandshakeException(FailureReason.UNKNOWN_CHALLENGE, "challengeId không khớp vòng hiện tại");
        }
        if (header.totalChunks() > challenge.maxChunks()) {
            throw new HandshakeException(FailureReason.OVERSIZED_PAYLOAD,
                    "totalChunks " + header.totalChunks() + " vượt maxChunks " + challenge.maxChunks() + " của challenge");
        }
        if (expectedTotal == -1) {
            expectedTotal = header.totalChunks();
            slots = new ChunkHeader[expectedTotal];
            clientEphemeralRaw = header.clientEphemeralRaw();
            clientNonce = header.clientNonce();
            // chưa có lỗi nào xảy ra ở dưới nên không cần hoàn tác
        } else {
            if (expectedTotal != header.totalChunks()) {
                throw new HandshakeException(FailureReason.MALFORMED, "tổng số phân đoạn thay đổi giữa chừng");
            }
            if (!MessageDigest.isEqual(clientEphemeralRaw, header.clientEphemeralRaw())
                    || !MessageDigest.isEqual(clientNonce, header.clientNonce())) {
                throw new HandshakeException(FailureReason.MALFORMED, "khóa tạm hoặc nonce của client thay đổi giữa các chunk");
            }
        }
        if (slots[header.chunkIndex()] != null) {
            throw new HandshakeException(FailureReason.MALFORMED, "phân đoạn " + header.chunkIndex() + " bị gửi lặp");
        }
        slots[header.chunkIndex()] = header;
        received++;
        totalBytes += packet.length;
        if (received == expectedTotal) {
            sealed = true;
            return Progress.COMPLETE;
        }
        return Progress.NEED_MORE;
    }

    /** Chỉ gọi sau khi {@link #accept} trả COMPLETE. Trả các chunk theo thứ tự chỉ số. */
    public synchronized List<ChunkHeader> completedChunks() {
        if (!sealed) {
            throw new IllegalStateException("Chưa nhận đủ chunk");
        }
        return List.of(slots.clone());
    }

    /** Xóa chunk đã nhận để client thử lại trong CÙNG vòng (challenge giữ nguyên). */
    public synchronized void reset() {
        slots = null;
        expectedTotal = -1;
        received = 0;
        totalBytes = 0;
        sealed = false;
        clientEphemeralRaw = null;
        clientNonce = null;
    }

    public OutgoingChallenge challenge() {
        return challenge;
    }

    /**
     * Phần nặng: dẫn xuất khóa MỘT lần, giải mã từng chunk, ghép, giải nén bị chặn, phân tích. Hàm tĩnh, không đụng
     * trạng thái chung, nên chạy được trên luồng bất đồng bộ.
     */
    public static ReportContents decode(OutgoingChallenge challenge, List<ChunkHeader> orderedChunks) throws HandshakeException {
        if (orderedChunks.isEmpty()) {
            throw new HandshakeException(FailureReason.MALFORMED, "không có chunk");
        }
        ChunkHeader first = orderedChunks.get(0);
        byte[] aesKey = HandshakeCodec.deriveSessionKey(challenge.serverEphemeral().getPrivate(), first.clientEphemeralRaw(),
                challenge.serverNonce(), first.clientNonce(), challenge.challengeId(), challenge.keyId());
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        List<byte[]> parts = new ArrayList<>(orderedChunks.size());
        for (ChunkHeader chunk : orderedChunks) {
            parts.add(HandshakeCodec.decryptChunk(chunk, aesKey));
        }
        for (byte[] part : parts) {
            compressed.writeBytes(part);
        }
        byte[] plaintext = HandshakeCodec.inflateBounded(compressed.toByteArray());
        return HandshakeCodec.parseReport(plaintext);
    }
}
