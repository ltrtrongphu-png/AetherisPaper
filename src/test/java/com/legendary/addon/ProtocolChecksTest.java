package com.legendary.addon;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Comparator;
import java.util.stream.Stream;

/** Cầu nối JUnit 5: mỗi phương thức check* của ProtocolChecks thành một test động (mvn verify). */
class ProtocolChecksTest {

    @TestFactory
    Stream<DynamicTest> protocolChecks() {
        ProtocolChecks target = new ProtocolChecks();
        return Arrays.stream(ProtocolChecks.class.getDeclaredMethods())
                .filter(m -> m.getName().startsWith("check") && m.getParameterCount() == 0)
                .sorted(Comparator.comparing(Method::getName))
                .map(m -> DynamicTest.dynamicTest(m.getName(), () -> {
                    try {
                        m.invoke(target);
                    } catch (InvocationTargetException ex) {
                        throw ex.getCause();
                    }
                }));
    }
}
