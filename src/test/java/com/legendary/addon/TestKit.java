package com.legendary.addon;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Bộ assert tối giản, KHÔNG phụ thuộc JUnit, để cùng một đoạn kiểm tra chạy được ở hai nơi:
 * (1) JUnit 5 qua {@link ProtocolChecksTest} khi người dùng chạy {@code mvn verify};
 * (2) hàm main của {@link CheckRunner} khi không có JUnit (môi trường không mạng).
 */
final class TestKit {

    private TestKit() {
    }

    static final HexFormat HEX = HexFormat.of();

    static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    static void assertEquals(Object expected, Object actual, String message) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(message + " | mong đợi=" + expected + " thực tế=" + actual);
        }
    }

    static void assertBytes(byte[] expected, byte[] actual, String message) {
        if (!Arrays.equals(expected, actual)) {
            throw new AssertionError(message + " | mong đợi=" + HEX.formatHex(expected) + " thực tế=" + HEX.formatHex(actual));
        }
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }

    static <T extends Throwable> T assertThrows(Class<T> type, ThrowingRunnable action, String message) {
        try {
            action.run();
        } catch (Throwable thrown) {
            if (type.isInstance(thrown)) {
                return type.cast(thrown);
            }
            throw new AssertionError(message + " | ném " + thrown + " thay vì " + type.getSimpleName(), thrown);
        }
        throw new AssertionError(message + " | không ném " + type.getSimpleName());
    }
}
