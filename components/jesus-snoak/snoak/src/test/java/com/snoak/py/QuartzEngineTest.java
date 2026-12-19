package com.snoak.py;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

@EnabledIfSystemProperty(named = "quartz.native.tests", matches = "true")
class QuartzEngineTest {
    @Test
    void executesSignedArithmeticAndReportsInvalidPrograms() {
        QuartzEngine engine = QuartzEngine.load();
        assertEquals(new QuartzEngine.Result(QuartzEngine.Status.SUCCESS, -256),
            engine.execute(new byte[] {0x10, (byte) 0x80, 0x05, 0x68, (byte) 0xac}));
        assertEquals(QuartzEngine.Status.STACK_UNDERFLOW,
            engine.execute(new byte[] {0x60}).status());
        assertEquals(QuartzEngine.Status.INVALID_PROGRAM,
            engine.execute(new byte[] {0x10}).status());
        assertThrows(IllegalArgumentException.class, () -> engine.execute(new byte[257]));
    }
}
