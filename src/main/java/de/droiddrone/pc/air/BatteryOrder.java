package de.droiddrone.pc.air;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The battery order of a follower group (PRD AC-30, FL-1, E5). Checked at every enter or exit, or every 5 minutes.
 * <p>
 * The WEDGE (2026-11-25, the pilot's Q-49: "lowest batteries lowest = at the front. The point is the lowest battery";
 * Q-55: places 1 the point, then left and right in turn): the lowest battery gets place 1, the next place 2, and so on
 * ({@link #places}); the next lead is the drone in the lowest place taken ({@link #nextLead(Map)}). The numbering keeps
 * the order when the wave moves each up one place. (The cube's layers of 8 went with it, 2026-11-25.)
 */
public final class BatteryOrder {
    private BatteryOrder() {
    }

    /**
     * Where everyone should be in the wedge: by battery, lowest first, in places 1, 2, 3 ... (no gaps: the wave closes
     * them). Equal batteries keep their order (the lower place first, a drone not placed yet after), then by id.
     *
     * @param now each drone's place number now; null for one not placed yet
     */
    public static Map<String, Integer> places(Map<String, Integer> now, Map<String, Double> battery) {
        List<String> ids = new ArrayList<>(now.keySet());
        ids.sort(Comparator.comparingDouble((String id) -> battery.getOrDefault(id, 100.0))
                .thenComparingInt(id -> now.get(id) == null ? Integer.MAX_VALUE : now.get(id))
                .thenComparing(id -> id));
        Map<String, Integer> out = new LinkedHashMap<>();
        for (int i = 0; i < ids.size(); i++) out.put(ids.get(i), i + 1);
        return out;
    }

    /** The next lead (DISCARD LEAD, a silent lead taken over; Q-48): the drone in the lowest place, null with none. */
    public static String nextLead(Map<String, Integer> places) {
        return places.entrySet().stream().filter(e -> e.getValue() != null)
                .min(Comparator.comparingInt((Map.Entry<String, Integer> e) -> e.getValue()).thenComparing(Map.Entry::getKey))
                .map(Map.Entry::getKey).orElse(null);
    }
}
