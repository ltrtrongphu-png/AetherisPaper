package com.legendary.addon;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Đọc protocol-vectors-v4.json (JSON phẳng: chuỗi và mảng chuỗi) bằng regex, không cần thư viện JSON. */
final class Vectors {

    private final String json;

    Vectors() {
        try (InputStream in = Vectors.class.getResourceAsStream("/protocol-vectors-v4.json")) {
            if (in == null) {
                throw new IllegalStateException("Thiếu protocol-vectors-v4.json trong classpath test");
            }
            json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    String str(String name) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(name) + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        if (!m.find()) {
            throw new IllegalStateException("Thiếu trường " + name);
        }
        return m.group(1);
    }

    int integer(String name) {
        return Integer.parseInt(str(name));
    }

    long longValue(String name) {
        return Long.parseLong(str(name));
    }

    byte[] bytes(String name) {
        return TestKit.HEX.parseHex(str(name));
    }

    List<String> list(String name) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(name) + "\"\\s*:\\s*\\[(.*?)\\]", Pattern.DOTALL).matcher(json);
        if (!m.find()) {
            throw new IllegalStateException("Thiếu mảng " + name);
        }
        List<String> out = new ArrayList<>();
        Matcher item = Pattern.compile("\"([^\"]*)\"").matcher(m.group(1));
        while (item.find()) {
            out.add(item.group(1));
        }
        return out;
    }

    List<byte[]> byteList(String name) {
        List<byte[]> out = new ArrayList<>();
        for (String s : list(name)) {
            out.add(TestKit.HEX.parseHex(s));
        }
        return out;
    }
}
