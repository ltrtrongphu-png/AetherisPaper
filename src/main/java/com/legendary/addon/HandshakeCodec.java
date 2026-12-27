package com.legendary.addon;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.NamedParameterSpec;
import java.security.spec.XECPublicKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Mã hóa/giải mã gói tin LegendaryMod <-> LegendaryPlugin Add-on, wire v4. KHÔNG phụ thuộc Bukkit/Paper
 * nên test độc lập được bằng JDK thuần. Định dạng byte là quy chuẩn trong PROTOCOL-CONTRACT.md (Phần A) và
 * phải khớp 100% với LegendaryProtocol phía mod Fabric; hai dự án KHÔNG import mã của nhau.
 *
 * <pre>
 * S2C challenge (159 B, không mã hóa, có chữ ký Ed25519):
 *   u8 version(4) | u8 keyId | u8 maxChunks | 16B challengeId | 32B serverNonce | 32B serverEphemeral
 *   | 4B scanFlags | 8B timestamp | 64B signature( "LegendaryMod-v4-Challenge\0" || 95 byte đầu )
 * C2S chunk (header 98 B):
 *   u8 version(4) | u8 keyId | 16B challengeId | 32B clientEphemeral | 32B clientNonce | u16 index | u16 total
 *   | 12B iv | ciphertext || 16B GCM tag ;  AAD = version||keyId||challengeId||index||total (22 B)
 * Khóa phiên = HKDF-SHA256(X25519, salt = serverNonce||clientNonce, info = "LegendaryMod-v4-Session\0"||challengeId||keyId)
 * </pre>
 */
public final class HandshakeCodec {

    public static final String CHALLENGE_CHANNEL = "legendary:challenge";
    public static final String RESPONSE_CHANNEL = "legendary:report";
    public static final int PROTOCOL_VERSION = 4;

    /** Cờ quét (scanFlags) - phải khớp LegendaryProtocol.SCAN_FLAG_* phía mod. */
    public static final int SCAN_FLAG_MODS = 0x01;
    public static final int SCAN_FLAG_CLASSPATH_AGENTS = 0x02;
    public static final int SCAN_FLAG_RESOURCE_PACKS = 0x04;
    public static final int SCAN_FLAG_MIXIN_CONFIGS = 0x08;

    public static final int CHALLENGE_ID_LEN = 16;
    public static final int NONCE_LEN = 32;
    public static final int X25519_KEY_LEN = 32;
    public static final int ED25519_SIG_LEN = 64;
    public static final int GCM_IV_LEN = 12;
    public static final int GCM_TAG_LEN = 16;
    private static final int GCM_TAG_BITS = GCM_TAG_LEN * 8;

    /** 1+1+1+16+32+32+4+8 = 95 byte được ký. */
    public static final int CHALLENGE_SIGNED_LEN = 3 + CHALLENGE_ID_LEN + NONCE_LEN + X25519_KEY_LEN + 4 + 8;
    public static final int CHALLENGE_LEN = CHALLENGE_SIGNED_LEN + ED25519_SIG_LEN;
    /** 1+1+16+32+32+2+2+12 = 98 byte header C2S. */
    public static final int REPORT_HEADER_LEN = 2 + CHALLENGE_ID_LEN + X25519_KEY_LEN + NONCE_LEN + 2 + 2 + GCM_IV_LEN;

    private static final byte[] SIGNATURE_CONTEXT = "LegendaryMod-v4-Challenge\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] HKDF_INFO_PREFIX = "LegendaryMod-v4-Session\0".getBytes(StandardCharsets.US_ASCII);

    /** Mỗi gói C2S tối đa 24.576 byte gồm cả header; tối đa 16 chunk; tổng ciphertext một vòng <= 384 KiB. */
    public static final int MAX_PACKET_BYTES = 24_576;
    public static final int MAX_CHUNKS = 16;
    public static final long MAX_TOTAL_CIPHERTEXT_BYTES = (long) MAX_CHUNKS * MAX_PACKET_BYTES;
    /** Chống Zip Bomb: tỷ lệ nén tối đa 20:1, dung lượng SAU giải nén tối đa 2 MiB. */
    public static final int MAX_COMPRESSION_RATIO = 20;
    public static final int MAX_DECOMPRESSED_BYTES = 2 * 1024 * 1024;
    public static final int MAX_ENTRIES = 4_096;
    /** Challenge cũ hơn mức này (tính ở phía client) bị coi là phát lại; server cũng dùng để hết hạn vòng. */
    public static final long CHALLENGE_MAX_AGE_MILLIS = 30_000L;

    public static final int MAX_FIELD_LENGTH = 64;
    public static final Pattern MOD_ID_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    public static final int HASH_LENGTH = 32;

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final HexFormat HEX = HexFormat.of();

    private HandshakeCodec() {
    }

    public enum FailureReason {
        MALFORMED, VERSION_MISMATCH, DECRYPTION_FAILED, UNKNOWN_CHALLENGE, OVERSIZED_PAYLOAD
    }

    public static final class HandshakeException extends Exception {
        private static final long serialVersionUID = 1L;
        private final FailureReason reason;

        public HandshakeException(FailureReason reason, String message) {
            super(message);
            this.reason = reason;
        }

        public FailureReason reason() {
            return reason;
        }
    }

    /** Danh tính Ed25519 của server (ký challenge). Private key KHÔNG bao giờ rời máy server. */
    public record ServerIdentity(int keyId, PublicKey publicKey, PrivateKey privateKey) {
        public ServerIdentity {
            if (keyId < 0 || keyId > 255) {
                throw new IllegalArgumentException("keyId phải trong khoảng 0..255");
            }
        }

        public String publicKeyBase64() {
            return Base64.getEncoder().encodeToString(ed25519PublicKeyToRaw(publicKey));
        }

        /** Dòng sẵn sàng dán vào legendary-trustanchor.txt của mod: {@code keyId:base64}. */
        public String trustAnchorLine() {
            return keyId + ":" + publicKeyBase64();
        }
    }

    public record OutgoingChallenge(byte[] wireBytes, int keyId, int maxChunks, byte[] challengeId, byte[] serverNonce,
                                    KeyPair serverEphemeral, long timestampMillis) {
    }

    public static OutgoingChallenge encodeChallenge(ServerIdentity identity, int scanFlags) throws GeneralSecurityException {
        return encodeChallenge(identity, scanFlags, System.currentTimeMillis());
    }

    /** Quá tải cho phép truyền timestamp tùy ý - chủ yếu phục vụ test (ngưỡng hết hạn 30s). */
    public static OutgoingChallenge encodeChallenge(ServerIdentity identity, int scanFlags, long timestampMillis)
            throws GeneralSecurityException {
        byte[] challengeId = new byte[CHALLENGE_ID_LEN];
        RANDOM.nextBytes(challengeId);
        byte[] serverNonce = new byte[NONCE_LEN];
        RANDOM.nextBytes(serverNonce);
        KeyPair serverEphemeral = KeyPairGenerator.getInstance("X25519").generateKeyPair();
        return encodeChallenge(identity, MAX_CHUNKS, scanFlags, timestampMillis, challengeId, serverNonce, serverEphemeral);
    }

    /**
     * Phiên bản tất định: mọi giá trị ngẫu nhiên được truyền vào. Ed25519 (RFC 8032) là tất định nên cùng đầu vào
     * cho cùng 159 byte - đây là cơ sở của bộ vector kiểm thử dùng chung với phía Fabric.
     */
    public static OutgoingChallenge encodeChallenge(ServerIdentity identity, int maxChunks, int scanFlags, long timestampMillis,
                                                    byte[] challengeId, byte[] serverNonce, KeyPair serverEphemeral)
            throws GeneralSecurityException {
        if (maxChunks < 1 || maxChunks > MAX_CHUNKS) {
            throw new IllegalArgumentException("maxChunks phải trong khoảng 1.." + MAX_CHUNKS);
        }
        if (challengeId.length != CHALLENGE_ID_LEN || serverNonce.length != NONCE_LEN) {
            throw new IllegalArgumentException("challengeId phải 16 byte và serverNonce phải 32 byte");
        }
        ByteBuffer signed = ByteBuffer.allocate(CHALLENGE_SIGNED_LEN);
        signed.put((byte) PROTOCOL_VERSION);
        signed.put((byte) identity.keyId());
        signed.put((byte) maxChunks);
        signed.put(challengeId);
        signed.put(serverNonce);
        signed.put(x25519PublicKeyToRaw(serverEphemeral.getPublic()));
        signed.putInt(scanFlags);
        signed.putLong(timestampMillis);
        byte[] signedPart = signed.array();

        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(identity.privateKey());
        signer.update(SIGNATURE_CONTEXT);
        signer.update(signedPart);
        byte[] signature = signer.sign();

        byte[] wire = new byte[CHALLENGE_LEN];
        System.arraycopy(signedPart, 0, wire, 0, CHALLENGE_SIGNED_LEN);
        System.arraycopy(signature, 0, wire, CHALLENGE_SIGNED_LEN, ED25519_SIG_LEN);
        return new OutgoingChallenge(wire, identity.keyId(), maxChunks, challengeId.clone(), serverNonce.clone(), serverEphemeral, timestampMillis);
    }

    public record ChunkHeader(int keyId, byte[] challengeId, byte[] clientEphemeralRaw, byte[] clientNonce,
                              int chunkIndex, int totalChunks, byte[] iv, byte[] ciphertext) {
    }

    /** Đọc phần header (chưa mã hóa) của một chunk; chưa giải mã. Byte đầu khác 4 -> VERSION_MISMATCH. */
    public static ChunkHeader decodeChunkHeader(byte[] data) throws HandshakeException {
        if (data == null || data.length == 0) {
            throw new HandshakeException(FailureReason.MALFORMED, "Gói rỗng");
        }
        int version = data[0] & 0xFF;
        if (version != PROTOCOL_VERSION) {
            throw new HandshakeException(FailureReason.VERSION_MISMATCH,
                    "Client dùng protocol " + version + " nhưng server dùng " + PROTOCOL_VERSION);
        }
        if (data.length > MAX_PACKET_BYTES) {
            throw new HandshakeException(FailureReason.OVERSIZED_PAYLOAD,
                    "Gói " + data.length + " byte vượt giới hạn " + MAX_PACKET_BYTES);
        }
        if (data.length < REPORT_HEADER_LEN + GCM_TAG_LEN) {
            throw new HandshakeException(FailureReason.MALFORMED, "Gói quá ngắn");
        }
        ByteBuffer in = ByteBuffer.wrap(data);
        in.get(); // version
        int keyId = in.get() & 0xFF;
        byte[] challengeId = new byte[CHALLENGE_ID_LEN];
        in.get(challengeId);
        byte[] clientEphemeralRaw = new byte[X25519_KEY_LEN];
        in.get(clientEphemeralRaw);
        byte[] clientNonce = new byte[NONCE_LEN];
        in.get(clientNonce);
        int chunkIndex = in.getShort() & 0xFFFF;
        int totalChunks = in.getShort() & 0xFFFF;
        if (totalChunks < 1 || totalChunks > MAX_CHUNKS || chunkIndex >= totalChunks) {
            throw new HandshakeException(FailureReason.MALFORMED, "Thông số phân đoạn không hợp lệ");
        }
        byte[] iv = new byte[GCM_IV_LEN];
        in.get(iv);
        byte[] ciphertext = new byte[in.remaining()];
        in.get(ciphertext);
        return new ChunkHeader(keyId, challengeId, clientEphemeralRaw, clientNonce, chunkIndex, totalChunks, iv, ciphertext);
    }

    /**
     * Dẫn xuất khóa phiên AES-256 MỘT LẦN mỗi vòng. Điểm X25519 bậc nhỏ làm KeyAgreement ném
     * InvalidKeyException (JDK kiểm tra kết quả toàn số 0) -> trả về DECRYPTION_FAILED.
     */
    public static byte[] deriveSessionKey(PrivateKey serverEphemeralPrivate, byte[] clientEphemeralRaw, byte[] serverNonce,
                                          byte[] clientNonce, byte[] challengeId, int keyId) throws HandshakeException {
        try {
            KeyAgreement ka = KeyAgreement.getInstance("X25519");
            ka.init(serverEphemeralPrivate);
            ka.doPhase(rawToX25519PublicKey(clientEphemeralRaw), true);
            byte[] sharedSecret = ka.generateSecret();
            byte[] info = new byte[HKDF_INFO_PREFIX.length + CHALLENGE_ID_LEN + 1];
            System.arraycopy(HKDF_INFO_PREFIX, 0, info, 0, HKDF_INFO_PREFIX.length);
            System.arraycopy(challengeId, 0, info, HKDF_INFO_PREFIX.length, CHALLENGE_ID_LEN);
            info[info.length - 1] = (byte) keyId;
            return hkdfSha256(sharedSecret, concat(serverNonce, clientNonce), info, 32);
        } catch (GeneralSecurityException | RuntimeException ex) {
            throw new HandshakeException(FailureReason.DECRYPTION_FAILED, "Không dẫn xuất được khóa phiên: " + ex.getMessage());
        }
    }

    /** Giải mã MỘT chunk bằng khóa phiên đã dẫn xuất. AAD gồm cả version và keyId nên sửa chúng làm tag sai. */
    public static byte[] decryptChunk(ChunkHeader header, byte[] aesKey) throws HandshakeException {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new GCMParameterSpec(GCM_TAG_BITS, header.iv()));
            cipher.updateAAD(buildAad(header.keyId(), header.challengeId(), header.chunkIndex(), header.totalChunks()));
            return cipher.doFinal(header.ciphertext());
        } catch (GeneralSecurityException ex) {
            throw new HandshakeException(FailureReason.DECRYPTION_FAILED,
                    "Giải mã thất bại - không khớp khóa phiên hoặc gói bị sửa");
        }
    }

    public static byte[] buildAad(int keyId, byte[] challengeId, int chunkIndex, int totalChunks) {
        ByteBuffer aad = ByteBuffer.allocate(2 + CHALLENGE_ID_LEN + 4);
        aad.put((byte) PROTOCOL_VERSION);
        aad.put((byte) keyId);
        aad.put(challengeId);
        aad.putShort((short) chunkIndex);
        aad.putShort((short) totalChunks);
        return aad.array();
    }

    /**
     * Giải nén có giới hạn chống Zip Bomb. Luồng zlib PHẢI kết thúc (finished) và không dư byte:
     * luồng bị cắt cụt hoặc có rác phía sau -> MALFORMED (bản v3 từng chấp nhận luồng cụt một cách im lặng).
     */
    public static byte[] inflateBounded(byte[] compressed) throws HandshakeException {
        Inflater inflater = new Inflater();
        inflater.setInput(compressed);
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(MAX_DECOMPRESSED_BYTES, Math.max(64, compressed.length * 4)));
        byte[] buffer = new byte[8192];
        try {
            while (!inflater.finished()) {
                int n = inflater.inflate(buffer);
                if (n == 0) {
                    if (inflater.needsDictionary()) {
                        throw new HandshakeException(FailureReason.MALFORMED, "Luồng nén đòi từ điển");
                    }
                    if (inflater.needsInput()) {
                        throw new HandshakeException(FailureReason.MALFORMED, "Luồng nén bị cắt cụt");
                    }
                }
                out.write(buffer, 0, n);
                if (out.size() > MAX_DECOMPRESSED_BYTES) {
                    throw new HandshakeException(FailureReason.OVERSIZED_PAYLOAD,
                            "Dữ liệu sau giải nén vượt " + MAX_DECOMPRESSED_BYTES + " byte - từ chối (chống zip bomb)");
                }
                if (out.size() > (long) compressed.length * MAX_COMPRESSION_RATIO) {
                    throw new HandshakeException(FailureReason.OVERSIZED_PAYLOAD,
                            "Tỷ lệ nén vượt " + MAX_COMPRESSION_RATIO + ":1 - từ chối (chống zip bomb)");
                }
            }
            if (inflater.getRemaining() != 0) {
                throw new HandshakeException(FailureReason.MALFORMED, "Có dữ liệu thừa sau luồng nén");
            }
        } catch (DataFormatException ex) {
            throw new HandshakeException(FailureReason.MALFORMED, "Dữ liệu nén hỏng: " + ex.getMessage());
        } finally {
            inflater.end();
        }
        return out.toByteArray();
    }

    public record ModEntry(String modId, String version, String sha256Hex) {
    }

    public record ReportContents(String modVersion, List<ModEntry> entries) {
    }

    /** Phân tích nội dung báo cáo (SAU KHI đã ghép đủ chunk, giải mã và giải nén). */
    public static ReportContents parseReport(byte[] plaintext) throws HandshakeException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(plaintext))) {
            String modVersion = in.readUTF();
            requireSafeText(modVersion);
            int count = in.readUnsignedShort();
            if (count > MAX_ENTRIES) {
                throw new HandshakeException(FailureReason.OVERSIZED_PAYLOAD, "Số mục " + count + " vượt tối đa " + MAX_ENTRIES);
            }
            List<ModEntry> entries = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String modId = in.readUTF();
                String version = in.readUTF();
                int hashLength = in.readUnsignedByte();
                if (!MOD_ID_PATTERN.matcher(modId).matches()) {
                    throw new HandshakeException(FailureReason.MALFORMED, "modid không hợp lệ");
                }
                requireSafeText(version);
                if (hashLength != 0 && hashLength != HASH_LENGTH) {
                    throw new HandshakeException(FailureReason.MALFORMED, "Độ dài hash không hợp lệ");
                }
                byte[] hash = new byte[hashLength];
                in.readFully(hash);
                entries.add(new ModEntry(modId.toLowerCase(Locale.ROOT), version, hashLength == 0 ? "" : HEX.formatHex(hash)));
            }
            if (in.available() != 0) {
                throw new HandshakeException(FailureReason.MALFORMED, "Dư dữ liệu cuối gói");
            }
            return new ReportContents(modVersion, List.copyOf(entries));
        } catch (IOException ex) {
            throw new HandshakeException(FailureReason.MALFORMED, "Dữ liệu bị cắt cụt: " + ex.getMessage());
        }
    }

    private static void requireSafeText(String text) throws HandshakeException {
        if (text.isEmpty() || text.length() > MAX_FIELD_LENGTH) {
            throw new HandshakeException(FailureReason.MALFORMED, "Chuỗi rỗng hoặc quá dài");
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 32 || c == 127 || c == '§') {
                throw new HandshakeException(FailureReason.MALFORMED, "Chuỗi chứa ký tự cấm");
            }
        }
    }

    static byte[] hkdfSha256(byte[] ikm, byte[] salt, byte[] info, int length) throws GeneralSecurityException {
        Mac extractMac = Mac.getInstance("HmacSHA256");
        extractMac.init(new SecretKeySpec(salt, "HmacSHA256"));
        byte[] prk = extractMac.doFinal(ikm);

        Mac expandMac = Mac.getInstance("HmacSHA256");
        expandMac.init(new SecretKeySpec(prk, "HmacSHA256"));
        byte[] okm = new byte[length];
        byte[] previousBlock = new byte[0];
        int position = 0;
        byte counter = 1;
        while (position < length) {
            expandMac.reset();
            expandMac.update(previousBlock);
            expandMac.update(info);
            expandMac.update(counter);
            previousBlock = expandMac.doFinal();
            int toCopy = Math.min(previousBlock.length, length - position);
            System.arraycopy(previousBlock, 0, okm, position, toCopy);
            position += toCopy;
            counter++;
        }
        return okm;
    }

    public static byte[] x25519PublicKeyToRaw(PublicKey publicKey) {
        BigInteger u = ((java.security.interfaces.XECPublicKey) publicKey).getU();
        byte[] bigEndian = u.toByteArray();
        byte[] raw = new byte[X25519_KEY_LEN];
        for (int i = 0; i < bigEndian.length && i < X25519_KEY_LEN; i++) {
            raw[i] = bigEndian[bigEndian.length - 1 - i];
        }
        return raw;
    }

    public static PublicKey rawToX25519PublicKey(byte[] raw) throws GeneralSecurityException {
        byte[] bigEndian = new byte[raw.length];
        for (int i = 0; i < raw.length; i++) {
            bigEndian[i] = raw[raw.length - 1 - i];
        }
        BigInteger u = new BigInteger(1, bigEndian);
        KeyFactory factory = KeyFactory.getInstance("X25519");
        return factory.generatePublic(new XECPublicKeySpec(NamedParameterSpec.X25519, u));
    }

    public static byte[] ed25519PublicKeyToRaw(PublicKey publicKey) {
        byte[] encoded = publicKey.getEncoded();
        return Arrays.copyOfRange(encoded, encoded.length - 32, encoded.length);
    }

    static byte[] concat(byte[] a, byte[] b) {
        byte[] result = new byte[a.length + b.length];
        System.arraycopy(a, 0, result, 0, a.length);
        System.arraycopy(b, 0, result, a.length, b.length);
        return result;
    }
}
