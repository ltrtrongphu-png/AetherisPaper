package com.legendary.addon;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Comparator;

/** Chạy mọi phương thức check* của ProtocolChecks mà không cần JUnit. Thoát mã 1 nếu có kiểm tra thất bại. */
public final class CheckRunner {

    private CheckRunner() {
    }

    public static void main(String[] args) throws Exception {
        ProtocolChecks target = new ProtocolChecks();
        int passed = 0;
        int failed = 0;
        Method[] methods = ProtocolChecks.class.getDeclaredMethods();
        Arrays.sort(methods, Comparator.comparing(Method::getName));
        for (Method method : methods) {
            if (!method.getName().startsWith("check") || method.getParameterCount() != 0) {
                continue;
            }
            try {
                method.invoke(target);
                passed++;
                System.out.println("PASS  " + method.getName());
            } catch (InvocationTargetException ex) {
                failed++;
                System.out.println("FAIL  " + method.getName() + " -> " + ex.getCause());
            }
        }
        System.out.println("---- Paper ProtocolChecks: " + passed + " đạt, " + failed + " lỗi");
        if (failed > 0) {
            System.exit(1);
        }
    }
}
