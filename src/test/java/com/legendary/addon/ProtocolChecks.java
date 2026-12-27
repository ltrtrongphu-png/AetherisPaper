package com.legendary.addon;

import com.legendary.addon.HandshakeCodec.ChunkHeader;
import com.legendary.addon.HandshakeCodec.FailureReason;
import com.legendary.addon.HandshakeCodec.HandshakeException;
import com.legendary.addon.HandshakeCodec.OutgoingChallenge;
import com.legendary.addon.HandshakeCodec.ReportContents;
import com.legendary.addon.HandshakeCodec.ServerIdentity;
import com.legendary.addon.ServerKeyStore.KeyStoreException;
import com.legendary.addon.ServerKeyStore.LoadResult;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.zip.Deflater;

import static com.legendary.addon.TestKit.assertBytes;
import static com.legendary.addon.TestKit.assertEquals;
import static com.legendary.addon.TestKit.assertThrows;
import static com.legendary.addon.TestKit.check;

/**
 * Các kiểm tra lõi giao thức v4 phía Paper. Mọi phương thức {@code check*} là một kiểm tra độc lập; xem {@link TestKit}.
 * Không dùng Bukkit/MockBukkit ở đây: chỉ logic thuần JDK mới kiểm chứng được mà không cần tải Paper.
 */
final class ProtocolChecks {

    private static final Vectors V = new Vectors();

    private static OutgoingChallenge vectorChallenge() throws Exception {
        ServerIdentity identity = VectorGenerator.vectorIdentity();
        KeyPair eph = VectorGenerator.x25519Pair(V.str("serverEphemeralPrivate"), V.str("serverEphemeralPublicRaw"));
        return HandshakeCodec.encodeChallenge(identity, V.integer("maxChunks"), V.integer("scanFlags"),
                V.longValue("timestampMillis"), V.bytes("challengeId"), V.bytes("serverNonce"), eph);
    }

    private static HandshakeException reasonOf(TestKit.ThrowingRunnable action, FailureReason expected, String what) {
        HandshakeException ex = assertThrows(HandshakeException.class, action, what);
        assertEquals(expected, ex.reason(), what + ": sai lý do");
        return ex;
    }

    // ---- hằng số và định dạng -------------------------------------------------------------------------------

    public void checkConstants() {
        assertEquals(4, HandshakeCodec.PROTOCOL_VERSION, "PROTOCOL_VERSION");
        assertEquals(159, HandshakeCodec.CHALLENGE_LEN, "độ dài challenge");
        assertEquals(95, HandshakeCodec.CHALLENGE_SIGNED_LEN, "phần được ký");
        assertEquals(98, HandshakeCodec.REPORT_HEADER_LEN, "header C2S");
        assertEquals(24_576, HandshakeCodec.MAX_PACKET_BYTES, "MAX_PACKET_BYTES");
        assertEquals(393_216L, HandshakeCodec.MAX_TOTAL_CIPHERTEXT_BYTES, "tổng 384 KiB");
        assertEquals(22, HandshakeCodec.buildAad(1, new byte[16], 0, 1).length, "độ dài AAD");
        assertEquals(24_462, HandshakeCodec.MAX_PACKET_BYTES - HandshakeCodec.REPORT_HEADER_LEN - HandshakeCodec.GCM_TAG_LEN,
                "dữ liệu tối đa mỗi chunk");
        assertEquals("legendary:challenge", HandshakeCodec.CHALLENGE_CHANNEL, "kênh challenge");
        assertEquals("legendary:report", HandshakeCodec.RESPONSE_CHANNEL, "kênh report");
    }

    // ---- vector dùng chung ----------------------------------------------------------------------------------

    public void checkVectorChallengeIsByteExact() throws Exception {
        OutgoingChallenge c = vectorChallenge();
        assertEquals(159, c.wireBytes().length, "độ dài");
        assertBytes(V.bytes("challenge"), c.wireBytes(), "challenge lệch vector (Ed25519 phải tất định)");
    }

    public void checkVectorSessionKey() throws Exception {
        byte[] key = HandshakeCodec.deriveSessionKey(
                VectorGenerator.x25519Pair(V.str("serverEphemeralPrivate"), V.str("serverEphemeralPublicRaw")).getPrivate(),
                V.bytes("clientEphemeralPublicRaw"), V.bytes("serverNonce"), V.bytes("clientNonce"), V.bytes("challengeId"), V.integer("keyId"));
        assertBytes(V.bytes("sessionKey"), key, "khóa phiên lệch vector");
    }

    public void checkVectorPacketsDecodeToExpectedReport() throws Exception {
        OutgoingChallenge c = vectorChallenge();
        ReportAssembler assembler = new ReportAssembler(c);
        List<byte[]> packets = V.byteList("packets");
        for (int i = 0; i < packets.size(); i++) {
            ReportAssembler.Progress progress = assembler.accept(packets.get(i));
            assertEquals(i + 1 == packets.size() ? ReportAssembler.Progress.COMPLETE : ReportAssembler.Progress.NEED_MORE, progress,
                    "tiến độ sau gói " + i);
        }
        ReportContents report = ReportAssembler.decode(c, assembler.completedChunks());
        assertEquals(V.str("selfVersion"), report.modVersion(), "modVersion");
        List<String> expected = V.list("entries");
        assertEquals(expected.size(), report.entries().size(), "số mục");
        for (int i = 0; i < expected.size(); i++) {
            String[] f = expected.get(i).split("\\|", -1);
            assertEquals(f[0], report.entries().get(i).modId(), "modId " + i);
            assertEquals(f[1], report.entries().get(i).version(), "version " + i);
            assertEquals(f[2], report.entries().get(i).sha256Hex(), "sha256 " + i);
        }
    }

    public void checkVectorPlaintextAndCompressedPartsAreConsistent() throws Exception {
        ByteArrayOutputStream joined = new ByteArrayOutputStream();
        for (byte[] part : V.byteList("compressedParts")) {
            joined.writeBytes(part);
        }
        assertBytes(V.bytes("plaintext"), HandshakeCodec.inflateBounded(joined.toByteArray()), "giải nén phải ra đúng plaintext");
        assertBytes(V.bytes("plaintext"), VectorGenerator.plaintext(V.list("entries")), "plaintext dựng lại từ entries");
    }

    public void checkChallengeSignatureHasDomainSeparation() throws Exception {
        OutgoingChallenge c = vectorChallenge();
        ServerIdentity id = VectorGenerator.vectorIdentity();
        byte[] wire = c.wireBytes();
        byte[] signed = Arrays.copyOfRange(wire, 0, 95);
        byte[] sig = Arrays.copyOfRange(wire, 95, 159);
        byte[] context = "LegendaryMod-v4-Challenge\0".getBytes(StandardCharsets.US_ASCII);

        Signature withContext = Signature.getInstance("Ed25519");
        withContext.initVerify(id.publicKey());
        withContext.update(context);
        withContext.update(signed);
        check(withContext.verify(sig), "chữ ký phải hợp lệ trên context||95 byte");

        Signature withoutContext = Signature.getInstance("Ed25519");
        withoutContext.initVerify(id.publicKey());
        withoutContext.update(signed);
        check(!withoutContext.verify(sig), "chữ ký KHÔNG được hợp lệ nếu thiếu tiền tố ngữ cảnh");
    }

    public void checkRandomChallengeFresh() throws Exception {
        ServerIdentity id = VectorGenerator.vectorIdentity();
        OutgoingChallenge a = HandshakeCodec.encodeChallenge(id, HandshakeCodec.SCAN_FLAG_MODS);
        OutgoingChallenge b = HandshakeCodec.encodeChallenge(id, HandshakeCodec.SCAN_FLAG_MODS);
        assertEquals(159, a.wireBytes().length, "độ dài");
        check(!Arrays.equals(a.challengeId(), b.challengeId()), "challengeId phải khác nhau");
        check(!Arrays.equals(a.serverNonce(), b.serverNonce()), "serverNonce phải khác nhau");
        assertEquals(HandshakeCodec.MAX_CHUNKS, a.maxChunks(), "maxChunks mặc định");
    }

    // ---- từ chối gói sai ------------------------------------------------------------------------------------

    public void checkWrongVersionIsVersionMismatch() throws Exception {
        byte[] packet = V.byteList("packets").get(0).clone();
        packet[0] = 3;
        reasonOf(() -> HandshakeCodec.decodeChunkHeader(packet), FailureReason.VERSION_MISMATCH, "gói v3");
    }

    public void checkEmptyAndShortPackets() {
        reasonOf(() -> HandshakeCodec.decodeChunkHeader(new byte[0]), FailureReason.MALFORMED, "gói rỗng");
        reasonOf(() -> HandshakeCodec.decodeChunkHeader(new byte[] {4, 1, 2, 3}), FailureReason.MALFORMED, "gói ngắn");
    }

    public void checkOversizedPacketRejected() {
        byte[] big = new byte[HandshakeCodec.MAX_PACKET_BYTES + 1];
        big[0] = 4;
        reasonOf(() -> HandshakeCodec.decodeChunkHeader(big), FailureReason.OVERSIZED_PAYLOAD, "gói lớn hơn 24576");
    }

    public void checkTamperedCiphertextFails() throws Exception {
        OutgoingChallenge c = vectorChallenge();
        ReportAssembler assembler = new ReportAssembler(c);
        List<byte[]> packets = V.byteList("packets");
        for (int i = 0; i < packets.size(); i++) {
            byte[] p = packets.get(i).clone();
            if (i == 1) {
                p[p.length - 20] ^= 0x01;
            }
            assembler.accept(p);
        }
        reasonOf(() -> ReportAssembler.decode(c, assembler.completedChunks()), FailureReason.DECRYPTION_FAILED, "ciphertext bị sửa");
    }

    public void checkSwappedChunkIndexFailsAad() throws Exception {
        OutgoingChallenge c = vectorChallenge();
        ReportAssembler assembler = new ReportAssembler(c);
        List<byte[]> packets = V.byteList("packets");
        int indexOffset = 2 + 16 + 32 + 32;
        for (int i = 0; i < packets.size(); i++) {
            byte[] p = packets.get(i).clone();
            if (i == 0) {
                p[indexOffset + 1] = 1; // đổi chunkIndex 0 -> 1
            } else if (i == 1) {
                p[indexOffset + 1] = 0; // đổi chunkIndex 1 -> 0
            }
            assembler.accept(p);
        }
        reasonOf(() -> ReportAssembler.decode(c, assembler.completedChunks()), FailureReason.DECRYPTION_FAILED, "hoán đổi chỉ số chunk");
    }

    public void checkSmallOrderClientKeyRejected() throws Exception {
        OutgoingChallenge c = vectorChallenge();
        byte[] p = V.byteList("packets").get(0).clone();
        Arrays.fill(p, 2 + 16, 2 + 16 + 32, (byte) 0); // điểm u = 0 (bậc nhỏ) -> shared secret toàn 0
        ReportAssembler assembler = new ReportAssembler(c);
        byte[][] others = V.byteList("packets").stream().skip(1).toArray(byte[][]::new);
        assembler.accept(p);
        for (byte[] other : others) {
            byte[] q = other.clone();
            Arrays.fill(q, 2 + 16, 2 + 16 + 32, (byte) 0);
            assembler.accept(q);
        }
        reasonOf(() -> ReportAssembler.decode(c, assembler.completedChunks()), FailureReason.DECRYPTION_FAILED, "khóa tạm bậc nhỏ");
    }

    // ---- ReportAssembler ------------------------------------------------------------------------------------

    public void checkAssemblerRejectsDuplicateAndLeavesStateIntact() throws Exception {
        OutgoingChallenge c = vectorChallenge();
        ReportAssembler assembler = new ReportAssembler(c);
        List<byte[]> packets = V.byteList("packets");
        assembler.accept(packets.get(0));
        reasonOf(() -> assembler.accept(packets.get(0)), FailureReason.MALFORMED, "chunk lặp");
        reasonOf(() -> assembler.accept(new byte[] {4, 1}), FailureReason.MALFORMED, "gói rác");
        for (int i = 1; i < packets.size(); i++) {
            assembler.accept(packets.get(i)); // gói lỗi trước đó KHÔNG được làm hỏng vòng
        }
        ReportContents report = ReportAssembler.decode(c, assembler.completedChunks());
        assertEquals(V.list("entries").size(), report.entries().size(), "vẫn giải mã được sau gói lỗi");
    }

    public void checkAssemblerRejectsForeignChallengeAndKey() throws Exception {
        OutgoingChallenge c = vectorChallenge();
        byte[] other = V.byteList("packets").get(0).clone();
        other[2] ^= 0x7F;
        reasonOf(() -> new ReportAssembler(c).accept(other), FailureReason.UNKNOWN_CHALLENGE, "challengeId lạ");
        byte[] wrongKey = V.byteList("packets").get(0).clone();
        wrongKey[1] = 9;
        reasonOf(() -> new ReportAssembler(c).accept(wrongKey), FailureReason.UNKNOWN_CHALLENGE, "keyId lạ");
    }

    public void checkAssemblerRejectsInconsistentTotalOrClientMaterial() throws Exception {
        OutgoingChallenge c = vectorChallenge();
        List<byte[]> packets = V.byteList("packets");
        int totalOffset = 2 + 16 + 32 + 32 + 2;
        ReportAssembler a = new ReportAssembler(c);
        a.accept(packets.get(0));
        byte[] changedTotal = packets.get(1).clone();
        changedTotal[totalOffset + 1] = (byte) (packets.size() - 1);
        reasonOf(() -> a.accept(changedTotal), FailureReason.MALFORMED, "totalChunks đổi giữa chừng");

        ReportAssembler b = new ReportAssembler(c);
        b.accept(packets.get(0));
        byte[] changedNonce = packets.get(1).clone();
        changedNonce[2 + 16 + 32] ^= 0x01;
        reasonOf(() -> b.accept(changedNonce), FailureReason.MALFORMED, "clientNonce đổi giữa chừng");

        ReportAssembler d = new ReportAssembler(c);
        d.accept(packets.get(0));
        byte[] changedEph = packets.get(1).clone();
        changedEph[2 + 16] ^= 0x01;
        reasonOf(() -> d.accept(changedEph), FailureReason.MALFORMED, "clientEphemeral đổi giữa chừng");
    }

    public void checkAssemblerEnforcesChallengeMaxChunks() throws Exception {
        OutgoingChallenge c = vectorChallenge(); // maxChunks = 4
        byte[] p = V.byteList("packets").get(0).clone();
        int totalOffset = 2 + 16 + 32 + 32 + 2;
        p[totalOffset + 1] = 5;
        reasonOf(() -> new ReportAssembler(c).accept(p), FailureReason.OVERSIZED_PAYLOAD, "totalChunks > maxChunks của challenge");
        p[totalOffset + 1] = 17;
        reasonOf(() -> new ReportAssembler(c).accept(p), FailureReason.MALFORMED, "totalChunks > 16");
    }

    public void checkAssemblerAcceptsSixteenMaxSizeChunksThenSeals() throws Exception {
        ServerIdentity id = VectorGenerator.vectorIdentity();
        OutgoingChallenge c = HandshakeCodec.encodeChallenge(id, HandshakeCodec.SCAN_FLAG_MODS); // maxChunks 16
        ReportAssembler assembler = new ReportAssembler(c);
        long sum = 0;
        for (int i = 0; i < 16; i++) {
            byte[] p = new byte[HandshakeCodec.MAX_PACKET_BYTES];
            p[0] = 4;
            p[1] = (byte) c.keyId();
            System.arraycopy(c.challengeId(), 0, p, 2, 16);
            p[2 + 16] = 9; // khóa tạm bất kỳ, assembler chưa giải mã
            p[2 + 16 + 32 + 32 + 1] = (byte) i;
            p[2 + 16 + 32 + 32 + 3] = 16;
            sum += p.length;
            ReportAssembler.Progress progress = assembler.accept(p);
            assertEquals(i == 15 ? ReportAssembler.Progress.COMPLETE : ReportAssembler.Progress.NEED_MORE, progress, "gói " + i);
        }
        assertEquals(HandshakeCodec.MAX_TOTAL_CIPHERTEXT_BYTES, sum, "16 gói đầy phải đúng bằng trần 384 KiB");
        byte[] extra = new byte[HandshakeCodec.MAX_PACKET_BYTES];
        extra[0] = 4;
        reasonOf(() -> assembler.accept(extra), FailureReason.MALFORMED, "gói thứ 17 sau khi vòng đã đóng");
    }

    public void checkAssemblerResetAllowsRetry() throws Exception {
        OutgoingChallenge c = vectorChallenge();
        ReportAssembler assembler = new ReportAssembler(c);
        List<byte[]> packets = V.byteList("packets");
        for (byte[] p : packets) {
            assembler.accept(p);
        }
        assembler.reset();
        for (byte[] p : packets) {
            assembler.accept(p);
        }
        ReportContents report = ReportAssembler.decode(c, assembler.completedChunks());
        check(!report.entries().isEmpty(), "sau reset vẫn giải mã được");
    }

    // ---- nén / giải nén -------------------------------------------------------------------------------------

    private static byte[] deflate(byte[] input) {
        return VectorGenerator.deflate(input);
    }

    public void checkInflateRejectsTruncatedStream() throws Exception {
        byte[] full = deflate(V.bytes("plaintext"));
        byte[] truncated = Arrays.copyOf(full, full.length - 5);
        reasonOf(() -> HandshakeCodec.inflateBounded(truncated), FailureReason.MALFORMED, "zlib bị cắt cụt");
    }

    public void checkInflateRejectsTrailingGarbage() throws Exception {
        byte[] full = deflate(V.bytes("plaintext"));
        byte[] padded = Arrays.copyOf(full, full.length + 3);
        reasonOf(() -> HandshakeCodec.inflateBounded(padded), FailureReason.MALFORMED, "rác sau luồng zlib");
    }

    public void checkInflateStopsZipBomb() {
        byte[] zeros = new byte[3 * 1024 * 1024];
        byte[] bomb = deflate(zeros);
        reasonOf(() -> HandshakeCodec.inflateBounded(bomb), FailureReason.OVERSIZED_PAYLOAD, "zip bomb 3 MiB");
        byte[] zeros1 = new byte[1024 * 1024];
        byte[] highRatio = deflate(zeros1);
        reasonOf(() -> HandshakeCodec.inflateBounded(highRatio), FailureReason.OVERSIZED_PAYLOAD, "tỷ lệ nén > 20:1");
    }

    public void checkInflateRejectsGarbage() {
        reasonOf(() -> HandshakeCodec.inflateBounded(new byte[] {1, 2, 3, 4, 5, 6, 7, 8}), FailureReason.MALFORMED, "dữ liệu không phải zlib");
    }

    // ---- parseReport ----------------------------------------------------------------------------------------

    private static byte[] report(String version, int declaredCount, List<String[]> entries, byte[] trailing) throws Exception {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(buf);
        out.writeUTF(version);
        out.writeShort(declaredCount);
        for (String[] e : entries) {
            out.writeUTF(e[0]);
            out.writeUTF(e[1]);
            out.writeByte(0);
        }
        out.write(trailing);
        return buf.toByteArray();
    }

    public void checkParseReportRejectsTooManyEntries() throws Exception {
        List<String[]> entries = new ArrayList<>();
        for (int i = 0; i < 4097; i++) {
            entries.add(new String[] {"m" + i, "1"});
        }
        reasonOf(() -> HandshakeCodec.parseReport(report("1", 4097, entries, new byte[0])), FailureReason.OVERSIZED_PAYLOAD, "4097 mục");
        List<String[]> ok = entries.subList(0, 4096);
        assertEquals(4096, HandshakeCodec.parseReport(report("1", 4096, ok, new byte[0])).entries().size(), "đúng 4096 mục");
    }

    public void checkParseReportValidation() throws Exception {
        reasonOf(() -> HandshakeCodec.parseReport(report("1", 1, List.<String[]>of(new String[] {"bad id!", "1"}), new byte[0])),
                FailureReason.MALFORMED, "modId có ký tự cấm");
        reasonOf(() -> HandshakeCodec.parseReport(report("1", 1, List.<String[]>of(new String[] {"ok", "1§c"}), new byte[0])),
                FailureReason.MALFORMED, "version chứa §");
        reasonOf(() -> HandshakeCodec.parseReport(report("1", 1, List.<String[]>of(new String[] {"ok", "1"}), new byte[] {0})),
                FailureReason.MALFORMED, "dư byte cuối");
        reasonOf(() -> HandshakeCodec.parseReport(report("1", 2, List.<String[]>of(new String[] {"ok", "1"}), new byte[0])),
                FailureReason.MALFORMED, "khai báo nhiều hơn thực tế");
        ReportContents r = HandshakeCodec.parseReport(report("1", 1, List.<String[]>of(new String[] {"MixedCase", "1"}), new byte[0]));
        assertEquals("mixedcase", r.entries().get(0).modId(), "modId được hạ chữ thường");
    }

    // ---- kho khóa -------------------------------------------------------------------------------------------

    private static Path tempDir() throws Exception {
        return Files.createTempDirectory("legendary-keys-");
    }

    public void checkKeyStoreCreatesAndReloadsSameKey() throws Exception {
        Path dir = tempDir().resolve("keys");
        LoadResult first = ServerKeyStore.loadOrCreate(dir, 1);
        check(first.created(), "lần đầu phải tạo mới");
        check(Files.exists(dir.resolve("server_1_private.key")) && Files.exists(dir.resolve("server_1_public.key")), "tên tệp theo keyId");
        LoadResult second = ServerKeyStore.loadOrCreate(dir, 1);
        check(!second.created(), "lần hai phải đọc lại");
        assertEquals(first.identity().trustAnchorLine(), second.identity().trustAnchorLine(), "cùng khóa");
        check(first.identity().trustAnchorLine().startsWith("1:"), "dòng Trust Anchor bắt đầu bằng keyId");
        LoadResult otherKey = ServerKeyStore.loadOrCreate(dir, 2);
        check(otherKey.created(), "keyId khác tạo cặp khóa riêng");
        check(!otherKey.identity().trustAnchorLine().substring(2).equals(first.identity().trustAnchorLine().substring(2)), "khóa khác nhau");
    }

    public void checkKeyStoreRefusesHalfPair() throws Exception {
        Path dir = tempDir();
        ServerKeyStore.loadOrCreate(dir, 1);
        Files.delete(dir.resolve("server_1_public.key"));
        assertThrows(KeyStoreException.class, () -> ServerKeyStore.loadOrCreate(dir, 1), "thiếu public key");
        check(!Files.exists(dir.resolve("server_1_public.key")), "không được tự sinh đè khi thiếu tệp");
        Path dir2 = tempDir();
        ServerKeyStore.loadOrCreate(dir2, 1);
        Files.delete(dir2.resolve("server_1_private.key"));
        assertThrows(KeyStoreException.class, () -> ServerKeyStore.loadOrCreate(dir2, 1), "thiếu private key");
    }

    public void checkKeyStoreRefusesMismatchedPair() throws Exception {
        Path dir = tempDir();
        ServerKeyStore.loadOrCreate(dir, 1);
        KeyPair other = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Files.writeString(dir.resolve("server_1_public.key"), Base64.getEncoder().encodeToString(other.getPublic().getEncoded()));
        assertThrows(KeyStoreException.class, () -> ServerKeyStore.loadOrCreate(dir, 1), "cặp khóa không khớp");
    }

    public void checkKeyStoreRefusesCorruptBase64() throws Exception {
        Path dir = tempDir();
        ServerKeyStore.loadOrCreate(dir, 1);
        Files.writeString(dir.resolve("server_1_private.key"), "!!!không-phải-base64!!!");
        assertThrows(KeyStoreException.class, () -> ServerKeyStore.loadOrCreate(dir, 1), "base64 hỏng");
    }

    public void checkKeyStoreMigratesV3Keys() throws Exception {
        Path dir = tempDir();
        KeyPair legacy = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Files.writeString(dir.resolve("server_private.key"), Base64.getEncoder().encodeToString(legacy.getPrivate().getEncoded()));
        Files.writeString(dir.resolve("server_public.key"), Base64.getEncoder().encodeToString(legacy.getPublic().getEncoded()));
        LoadResult result = ServerKeyStore.loadOrCreate(dir, 1);
        check(result.migratedFromV3() && !result.created(), "phải migrate, không tạo mới");
        assertEquals(1 + ":" + Base64.getEncoder().encodeToString(HandshakeCodec.ed25519PublicKeyToRaw(legacy.getPublic())),
                result.identity().trustAnchorLine(), "giữ nguyên khóa cũ để Trust Anchor chỉ cần đổi định dạng");
        check(Files.exists(dir.resolve("server_1_private.key")), "đã có tệp mới");
        check(!Files.exists(dir.resolve("server_private.key")), "tệp v3 đã được đổi tên");
        check(Files.exists(dir.resolve("server_private.key.v3.bak")), "có bản sao lưu v3");
        check(!ServerKeyStore.loadOrCreate(dir, 1).migratedFromV3(), "lần sau không migrate nữa");
    }

    public void checkKeyStoreDoesNotMigrateIntoOtherKeyId() throws Exception {
        Path dir = tempDir();
        KeyPair legacy = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Files.writeString(dir.resolve("server_private.key"), Base64.getEncoder().encodeToString(legacy.getPrivate().getEncoded()));
        Files.writeString(dir.resolve("server_public.key"), Base64.getEncoder().encodeToString(legacy.getPublic().getEncoded()));
        LoadResult result = ServerKeyStore.loadOrCreate(dir, 2);
        check(result.created() && !result.migratedFromV3(), "keyId 2 sinh khóa mới, không dùng khóa v3");
        check(Files.exists(dir.resolve("server_private.key")), "khóa v3 giữ nguyên chỗ cũ");
    }

    public void checkKeyStoreRejectsBadKeyId() throws Exception {
        Path dir = tempDir();
        assertThrows(KeyStoreException.class, () -> ServerKeyStore.loadOrCreate(dir, 256), "keyId 256");
        assertThrows(KeyStoreException.class, () -> ServerKeyStore.loadOrCreate(dir, -1), "keyId -1");
    }

    // ---- cổng xác minh -------------------------------------------------------------------------------------

    public void checkRegistryIsFailClosed() {
        VerificationRegistry reg = new VerificationRegistry();
        java.util.UUID stranger = java.util.UUID.randomUUID();
        assertEquals(VerificationRegistry.State.PENDING, reg.state(stranger), "người lạ phải là PENDING");
        check(reg.isRestricted(stranger, true, false), "người lạ bị chặn khi cổng bật");
        check(!reg.isRestricted(stranger, false, false), "cổng tắt thì không chặn");
        check(!reg.isRestricted(stranger, true, true), "quyền bypass thì không chặn");
    }

    public void checkRegistryTransitions() {
        VerificationRegistry reg = new VerificationRegistry();
        java.util.UUID id = java.util.UUID.randomUUID();
        reg.markPending(id);
        check(reg.isRestricted(id, true, false), "PENDING bị chặn");
        reg.markVerified(id);
        check(!reg.isRestricted(id, true, false) && reg.isVerified(id), "VERIFIED không bị chặn");
        reg.markPending(id); // revert-on-heartbeat-failure
        check(reg.isRestricted(id, true, false), "quay lại PENDING bị chặn lại");
        reg.remove(id);
        assertEquals(VerificationRegistry.State.PENDING, reg.state(id), "sau khi thoát quay về mặc định PENDING");
        assertEquals(0, reg.size(), "không rò rỉ");
        reg.markVerified(id);
        reg.clear();
        check(!reg.isVerified(id), "clear xóa sạch");
    }

    public void checkMessageCooldown() {
        MessageCooldown cd = new MessageCooldown();
        java.util.UUID id = java.util.UUID.randomUUID();
        check(cd.tryAcquire(id, 1_000, 3_000), "lần đầu được gửi");
        check(!cd.tryAcquire(id, 3_999, 3_000), "trong 3 giây không gửi");
        check(cd.tryAcquire(id, 4_000, 3_000), "đủ 3 giây thì gửi");
        check(!cd.tryAcquire(id, 4_001, 3_000), "lần gửi trước được ghi nhận");
        check(cd.tryAcquire(id, 100, 3_000), "đồng hồ lùi (clock skew) không khóa vĩnh viễn");
        cd.remove(id);
        check(cd.tryAcquire(id, 100, 3_000), "sau remove gửi lại được");
    }
}
