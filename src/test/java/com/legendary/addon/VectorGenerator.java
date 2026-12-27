package com.legendary.addon;

import com.legendary.addon.HandshakeCodec.OutgoingChallenge;
import com.legendary.addon.HandshakeCodec.ServerIdentity;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.NamedParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.security.spec.XECPrivateKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.Deflater;

/**
 * Sinh {@code protocol-vectors-v4.json}: bộ vector kiểm thử TẤT ĐỊNH dùng chung Paper và Fabric.
 * Khóa lấy từ các vector chuẩn công khai (RFC 8032 mục 7.1 TEST 1 cho Ed25519; RFC 7748 mục 6.1 cho X25519)
 * nên không có bí mật nào. Chạy: {@code java VectorGenerator <đường-dẫn-ra>}. Tệp kết quả được dán NGUYÊN VĂN sang Fabric.
 * Cố ý dùng JSON phẳng (chỉ chuỗi và mảng chuỗi) để phía Fabric đọc bằng regex, không cần thư viện JSON.
 */
public final class VectorGenerator {

    static final String ED_SEED = "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60";
    static final String ED_PUBLIC = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a";
    static final String X_ALICE_PRIVATE = "77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a";
    static final String X_ALICE_PUBLIC = "8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a";
    static final String X_BOB_PRIVATE = "5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb";
    static final String X_BOB_PUBLIC = "de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f";

    static final int KEY_ID = 1;
    static final int MAX_CHUNKS = 4;
    static final long TIMESTAMP = 1_767_225_600_000L;
    static final String SELF_VERSION = "3.0.0";
    static final int SPLIT_SIZE = 96;

    private VectorGenerator() {
    }

    static byte[] seq(int start, int len) {
        byte[] b = new byte[len];
        for (int i = 0; i < len; i++) {
            b[i] = (byte) (start + i);
        }
        return b;
    }

    static ServerIdentity vectorIdentity() throws Exception {
        byte[] header = TestKit.HEX.parseHex("302e020100300506032b657004220420");
        byte[] pkcs8 = new byte[header.length + 32];
        System.arraycopy(header, 0, pkcs8, 0, header.length);
        System.arraycopy(TestKit.HEX.parseHex(ED_SEED), 0, pkcs8, header.length, 32);
        byte[] x509Header = TestKit.HEX.parseHex("302a300506032b6570032100");
        byte[] x509 = new byte[x509Header.length + 32];
        System.arraycopy(x509Header, 0, x509, 0, x509Header.length);
        System.arraycopy(TestKit.HEX.parseHex(ED_PUBLIC), 0, x509, x509Header.length, 32);
        KeyFactory kf = KeyFactory.getInstance("Ed25519");
        PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
        PublicKey pub = kf.generatePublic(new X509EncodedKeySpec(x509));
        return new ServerIdentity(KEY_ID, pub, priv);
    }

    static KeyPair x25519Pair(String privHex, String pubHex) throws Exception {
        KeyFactory kf = KeyFactory.getInstance("X25519");
        PrivateKey priv = kf.generatePrivate(new XECPrivateKeySpec(NamedParameterSpec.X25519, TestKit.HEX.parseHex(privHex)));
        PublicKey pub = HandshakeCodec.rawToX25519PublicKey(TestKit.HEX.parseHex(pubHex));
        return new KeyPair(pub, priv);
    }

    static byte[] sha256(String s) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
    }

    static byte[] deflate(byte[] input) {
        Deflater d = new Deflater(Deflater.DEFAULT_COMPRESSION);
        d.setInput(input);
        d.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        while (!d.finished()) {
            out.write(buf, 0, d.deflate(buf));
        }
        d.end();
        return out.toByteArray();
    }

    /** modId|version|sha256hex (hex rỗng = không có hash). */
    static List<String> entryLines() throws Exception {
        List<String> entries = new ArrayList<>();
        entries.add("fabric-api|0.150.0+26.3|" + TestKit.HEX.formatHex(sha256("fabric-api")));
        entries.add("fabricloader|0.19.5|" + TestKit.HEX.formatHex(sha256("fabricloader")));
        entries.add("legendarymod|3.0.0|" + TestKit.HEX.formatHex(sha256("legendarymod")));
        entries.add("minecraft|26.3|");
        entries.add("sodium|0.9.0|" + TestKit.HEX.formatHex(sha256("sodium")));
        entries.add("xray-ultimate|1.0|" + TestKit.HEX.formatHex(sha256("xray-ultimate")));
        return entries;
    }

    static byte[] plaintext(List<String> entryLines) throws Exception {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(buffer);
        out.writeUTF(SELF_VERSION);
        out.writeShort(entryLines.size());
        for (String line : entryLines) {
            String[] f = line.split("\\|", -1);
            byte[] hash = f[2].isEmpty() ? new byte[0] : TestKit.HEX.parseHex(f[2]);
            out.writeUTF(f[0]);
            out.writeUTF(f[1]);
            out.writeByte(hash.length);
            out.write(hash);
        }
        return buffer.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            System.err.println("Cách dùng: VectorGenerator <tệp-json-đầu-ra>");
            System.exit(2);
        }
        ServerIdentity identity = vectorIdentity();
        KeyPair serverEphemeral = x25519Pair(X_ALICE_PRIVATE, X_ALICE_PUBLIC);
        KeyPair clientEphemeral = x25519Pair(X_BOB_PRIVATE, X_BOB_PUBLIC);
        // tự kiểm: khóa công khai X25519 thật sự khớp khóa riêng (điểm cơ sở u=9)
        byte[] base = new byte[32];
        base[0] = 9;
        for (String[] pair : new String[][] {{X_ALICE_PRIVATE, X_ALICE_PUBLIC}, {X_BOB_PRIVATE, X_BOB_PUBLIC}}) {
            KeyAgreement ka = KeyAgreement.getInstance("X25519");
            ka.init(x25519Pair(pair[0], pair[1]).getPrivate());
            ka.doPhase(HandshakeCodec.rawToX25519PublicKey(base), true);
            TestKit.assertBytes(TestKit.HEX.parseHex(pair[1]), ka.generateSecret(), "khóa công khai X25519 không khớp khóa riêng");
        }

        byte[] challengeId = seq(0x00, 16);
        byte[] serverNonce = seq(0x20, 32);
        byte[] clientNonce = seq(0x40, 32);
        OutgoingChallenge challenge = HandshakeCodec.encodeChallenge(identity, MAX_CHUNKS, HandshakeCodec.SCAN_FLAG_MODS,
                TIMESTAMP, challengeId, serverNonce, serverEphemeral);

        List<String> entries = entryLines();
        byte[] plaintext = plaintext(entries);
        byte[] compressed = deflate(plaintext);
        List<byte[]> parts = new ArrayList<>();
        for (int off = 0; off < compressed.length; off += SPLIT_SIZE) {
            parts.add(Arrays.copyOfRange(compressed, off, Math.min(compressed.length, off + SPLIT_SIZE)));
        }
        if (parts.size() < 2 || parts.size() > MAX_CHUNKS) {
            throw new IllegalStateException("Cần 2.." + MAX_CHUNKS + " chunk để vector kiểm tra ghép chunk, hiện có " + parts.size());
        }

        KeyAgreement ka = KeyAgreement.getInstance("X25519");
        ka.init(serverEphemeral.getPrivate());
        ka.doPhase(clientEphemeral.getPublic(), true);
        byte[] shared = ka.generateSecret();
        byte[] sessionKey = HandshakeCodec.deriveSessionKey(serverEphemeral.getPrivate(),
                TestKit.HEX.parseHex(X_BOB_PUBLIC), serverNonce, clientNonce, challengeId, KEY_ID);

        List<String> ivs = new ArrayList<>();
        List<String> packets = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            byte[] iv = seq(0x70 + i * 16, 12);
            ivs.add(TestKit.HEX.formatHex(iv));
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(sessionKey, "AES"), new GCMParameterSpec(128, iv));
            cipher.updateAAD(HandshakeCodec.buildAad(KEY_ID, challengeId, i, parts.size()));
            byte[] ciphertext = cipher.doFinal(parts.get(i));
            ByteArrayOutputStream pkt = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(pkt);
            out.writeByte(HandshakeCodec.PROTOCOL_VERSION);
            out.writeByte(KEY_ID);
            out.write(challengeId);
            out.write(TestKit.HEX.parseHex(X_BOB_PUBLIC));
            out.write(clientNonce);
            out.writeShort(i);
            out.writeShort(parts.size());
            out.write(iv);
            out.write(ciphertext);
            packets.add(TestKit.HEX.formatHex(pkt.toByteArray()));
        }

        StringBuilder json = new StringBuilder("{\n");
        field(json, "comment", "LegendaryMod wire v4 test vectors. Keys are public RFC test keys (RFC 8032 7.1 TEST 1, RFC 7748 6.1). Generated by Paper VectorGenerator; copy verbatim to Fabric.");
        field(json, "protocolVersion", "4");
        field(json, "keyId", String.valueOf(KEY_ID));
        field(json, "maxChunks", String.valueOf(MAX_CHUNKS));
        field(json, "scanFlags", String.valueOf(HandshakeCodec.SCAN_FLAG_MODS));
        field(json, "timestampMillis", String.valueOf(TIMESTAMP));
        field(json, "ed25519Seed", ED_SEED);
        field(json, "ed25519PublicRaw", ED_PUBLIC);
        field(json, "serverEphemeralPrivate", X_ALICE_PRIVATE);
        field(json, "serverEphemeralPublicRaw", X_ALICE_PUBLIC);
        field(json, "clientEphemeralPrivate", X_BOB_PRIVATE);
        field(json, "clientEphemeralPublicRaw", X_BOB_PUBLIC);
        field(json, "challengeId", TestKit.HEX.formatHex(challengeId));
        field(json, "serverNonce", TestKit.HEX.formatHex(serverNonce));
        field(json, "clientNonce", TestKit.HEX.formatHex(clientNonce));
        field(json, "selfVersion", SELF_VERSION);
        array(json, "entries", entries);
        field(json, "plaintext", TestKit.HEX.formatHex(plaintext));
        List<String> partHex = new ArrayList<>();
        for (byte[] p : parts) {
            partHex.add(TestKit.HEX.formatHex(p));
        }
        array(json, "compressedParts", partHex);
        array(json, "ivs", ivs);
        field(json, "sharedSecret", TestKit.HEX.formatHex(shared));
        field(json, "sessionKey", TestKit.HEX.formatHex(sessionKey));
        field(json, "challenge", TestKit.HEX.formatHex(challenge.wireBytes()));
        json.append("  \"packets\": [\n");
        for (int i = 0; i < packets.size(); i++) {
            json.append("    \"").append(packets.get(i)).append('"').append(i + 1 < packets.size() ? ",\n" : "\n");
        }
        json.append("  ]\n}\n");
        Files.writeString(Path.of(args[0]), json.toString(), StandardCharsets.UTF_8);
        System.out.println("Đã ghi " + args[0] + " (" + parts.size() + " chunk, challenge " + challenge.wireBytes().length + " byte)");
    }

    private static void field(StringBuilder json, String name, String value) {
        json.append("  \"").append(name).append("\": \"").append(value).append("\",\n");
    }

    private static void array(StringBuilder json, String name, List<String> values) {
        json.append("  \"").append(name).append("\": [");
        for (int i = 0; i < values.size(); i++) {
            json.append(i == 0 ? "" : ", ").append('"').append(values.get(i)).append('"');
        }
        json.append("],\n");
    }
}
