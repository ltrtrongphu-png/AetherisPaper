package com.legendary.addon;

import com.legendary.addon.HandshakeCodec.ServerIdentity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * Lưu khóa Ed25519 của server theo keyId: {@code server_<keyId>_private.key} và {@code server_<keyId>_public.key}.
 * Thuần JDK, không Bukkit. Nguyên tắc:
 *  - ghi nguyên tử (tệp tạm cùng thư mục rồi move), cố đặt quyền 600 trên hệ POSIX (Windows: không bảo đảm, ghi rõ trong README);
 *  - NẾU chỉ tồn tại MỘT trong hai tệp của cặp khóa thì TỪ CHỐI (ném {@link KeyStoreException}), tuyệt đối không tự sinh đè;
 *  - kiểm tra cặp khóa khớp nhau (ký thử rồi xác minh) trước khi dùng;
 *  - migrate khóa v3 ({@code server_private.key}/{@code server_public.key}) sang {@code server_1_*} khi keyId = 1, giữ bản sao lưu.
 * KHÔNG BAO GIỜ log hay in khóa riêng.
 */
public final class ServerKeyStore {

    /** Lỗi khóa nghiêm trọng: plugin phải tự tắt thay vì chạy với khóa không rõ nguồn. */
    public static final class KeyStoreException extends IOException {
        private static final long serialVersionUID = 1L;

        public KeyStoreException(String message) {
            super(message);
        }

        public KeyStoreException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public record LoadResult(ServerIdentity identity, boolean created, boolean migratedFromV3) {
    }

    private ServerKeyStore() {
    }

    public static Path privatePath(Path keysDir, int keyId) {
        return keysDir.resolve("server_" + keyId + "_private.key");
    }

    public static Path publicPath(Path keysDir, int keyId) {
        return keysDir.resolve("server_" + keyId + "_public.key");
    }

    public static LoadResult loadOrCreate(Path keysDir, int keyId) throws IOException, GeneralSecurityException {
        if (keyId < 0 || keyId > 255) {
            throw new KeyStoreException("handshake.key-id phải trong khoảng 0..255, nhận " + keyId);
        }
        Files.createDirectories(keysDir);
        Path priv = privatePath(keysDir, keyId);
        Path pub = publicPath(keysDir, keyId);
        boolean hasPriv = Files.exists(priv);
        boolean hasPub = Files.exists(pub);
        if (hasPriv != hasPub) {
            throw new KeyStoreException("Chỉ có một trong hai tệp khóa của keyId " + keyId + " (" + (hasPriv ? priv : pub).getFileName()
                    + "). Plugin từ chối tự sinh khóa mới để không làm mất khóa cũ. Hãy khôi phục tệp còn thiếu từ bản sao lưu, "
                    + "hoặc xóa tệp còn lại nếu bạn CHẮC CHẮN muốn tạo khóa mới (mod sẽ phải cập nhật Trust Anchor).");
        }
        if (hasPriv) {
            return new LoadResult(read(priv, pub, keyId), false, false);
        }

        Path legacyPriv = keysDir.resolve("server_private.key");
        Path legacyPub = keysDir.resolve("server_public.key");
        boolean legacyPrivExists = Files.exists(legacyPriv);
        boolean legacyPubExists = Files.exists(legacyPub);
        if (keyId == 1 && (legacyPrivExists || legacyPubExists)) {
            if (!(legacyPrivExists && legacyPubExists)) {
                throw new KeyStoreException("Khóa v3 cũ chỉ còn một tệp trong " + keysDir + ". Hãy khôi phục cả cặp "
                        + "server_private.key / server_public.key hoặc xóa tệp lẻ.");
            }
            ServerIdentity legacy = read(legacyPriv, legacyPub, keyId);
            writeAtomic(priv, Files.readString(legacyPriv, StandardCharsets.US_ASCII).trim(), true);
            writeAtomic(pub, Files.readString(legacyPub, StandardCharsets.US_ASCII).trim(), false);
            Files.move(legacyPriv, keysDir.resolve("server_private.key.v3.bak"), StandardCopyOption.REPLACE_EXISTING);
            Files.move(legacyPub, keysDir.resolve("server_public.key.v3.bak"), StandardCopyOption.REPLACE_EXISTING);
            return new LoadResult(legacy, false, true);
        }

        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        writeAtomic(priv, Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()), true);
        writeAtomic(pub, Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()), false);
        return new LoadResult(new ServerIdentity(keyId, pair.getPublic(), pair.getPrivate()), true, false);
    }

    private static ServerIdentity read(Path privPath, Path pubPath, int keyId) throws IOException, GeneralSecurityException {
        try {
            byte[] privBytes = Base64.getDecoder().decode(Files.readString(privPath, StandardCharsets.US_ASCII).trim());
            byte[] pubBytes = Base64.getDecoder().decode(Files.readString(pubPath, StandardCharsets.US_ASCII).trim());
            KeyFactory kf = KeyFactory.getInstance("Ed25519");
            PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(privBytes));
            PublicKey pub = kf.generatePublic(new X509EncodedKeySpec(pubBytes));
            requireMatchingPair(priv, pub, privPath.getFileName().toString());
            return new ServerIdentity(keyId, pub, priv);
        } catch (IllegalArgumentException | java.nio.charset.CharacterCodingException
                 | java.security.spec.InvalidKeySpecException ex) {
            throw new KeyStoreException("Tệp khóa hỏng hoặc sai định dạng: " + privPath.getFileName(), ex);
        }
    }

    private static void requireMatchingPair(PrivateKey priv, PublicKey pub, String name) throws GeneralSecurityException, KeyStoreException {
        byte[] probe = "LegendaryMod-keypair-check".getBytes(StandardCharsets.US_ASCII);
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(priv);
        signer.update(probe);
        byte[] sig = signer.sign();
        Signature verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(pub);
        verifier.update(probe);
        if (!verifier.verify(sig)) {
            throw new KeyStoreException("Khóa công khai không khớp khóa riêng (" + name + "). Từ chối khởi động.");
        }
    }

    private static void writeAtomic(Path target, String content, boolean secret) throws IOException {
        Path tmp = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
        try {
            Files.writeString(tmp, content, StandardCharsets.US_ASCII);
            if (secret) {
                try {
                    Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"));
                } catch (UnsupportedOperationException | IOException ignored) {
                    // Windows hoặc hệ tệp không hỗ trợ POSIX: không thể bảo đảm quyền truy cập, đã ghi chú trong README.
                }
            }
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
