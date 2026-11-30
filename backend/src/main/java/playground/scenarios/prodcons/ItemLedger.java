package playground.scenarios.prodcons;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bookkeeping that is independent of the buffer under test: which item ids were produced and how often
 * each was consumed. Uses concurrent collections so the bookkeeping itself never causes errors.
 *
 * <ul>
 *   <li>duplicate = an id consumed more than once</li>
 *   <li>lost = an id that was produced but was never consumed and is not in the buffer any more
 *       (it was overwritten, or it is stranded after the run ended)</li>
 * </ul>
 */
final class ItemLedger {
    private final AtomicInteger nextId = new AtomicInteger(1);
    private final Set<Integer> produced = ConcurrentHashMap.newKeySet();
    private final Map<Integer, Integer> timesConsumed = new ConcurrentHashMap<>();
    private final AtomicInteger consumeOperations = new AtomicInteger();

    /** A fresh, unique, positive item id. */
    int newItemId() {
        return nextId.getAndIncrement();
    }

    /** Call AFTER the item was written into the buffer. */
    void markProduced(int item) {
        produced.add(item);
    }

    /** Call BEFORE the item is removed from its slot (so a snapshot never sees it as lost in between). */
    void markConsumed(int item) {
        timesConsumed.merge(item, 1, Integer::sum);
        consumeOperations.incrementAndGet();
    }

    int producedCount() {
        return produced.size();
    }

    int consumedCount() {
        return consumeOperations.get();
    }

    List<Integer> duplicates() {
        List<Integer> result = new ArrayList<>();
        timesConsumed.forEach((id, n) -> {
            if (n > 1) result.add(id);
        });
        result.sort(null);
        return result;
    }

    /**
     * Lost items. {@code slotsNow} is the buffer content; items still sitting there are not lost yet.
     * Order matters for a race-free snapshot: first copy the produced ids, then the caller copies the
     * slots, then we test "consumed?" last.
     */
    List<Integer> lost(List<Integer> producedSnapshot, List<Integer> slotsNow) {
        Set<Integer> inBuffer = new HashSet<>(slotsNow);
        List<Integer> result = new ArrayList<>();
        for (int id : producedSnapshot) {
            if (!timesConsumed.containsKey(id) && !inBuffer.contains(id)) result.add(id);
        }
        result.sort(null);
        return result;
    }

    List<Integer> producedSnapshot() {
        return new ArrayList<>(produced);
    }
}
