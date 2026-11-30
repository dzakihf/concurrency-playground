package playground.sync;

import org.junit.jupiter.api.Test;
import playground.core.TracedSharedInt;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DefaultTracedSharedIntTest {

    @Test
    void readAndWriteEmitSilentVariantsDoNot() {
        SyncTestSupport s = new SyncTestSupport();
        TracedSharedInt counter = s.sync.sharedInt("counter", 5);
        assertEquals(5, counter.read());
        counter.write(counter.readSilently() + 1);
        counter.writeSilently(42);
        assertEquals(42, counter.readSilently());
        assertEquals(List.of("SHARED_READ counter {value=5}", "SHARED_WRITE counter {value=6}"),
                s.eventsOf(Thread.currentThread()));
    }

    @Test
    void valueIsAPlainField() throws Exception {
        Field f = DefaultTracedSharedInt.class.getDeclaredField("value");
        assertEquals(int.class, f.getType());
        assertFalse(Modifier.isVolatile(f.getModifiers()), "must not be volatile, races must be possible");
    }
}
