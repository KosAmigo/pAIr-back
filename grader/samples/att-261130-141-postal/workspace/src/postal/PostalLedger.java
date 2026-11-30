package postal;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public final class PostalLedger {
    private final PostalCostParser parser = new PostalCostParser();
    private final Map<String, Long> costs = new LinkedHashMap<>();

    public void load(String content) {
        Map<String, Long> imported = parser.parse(content);
        costs.clear();
        costs.putAll(imported);
    }

    public long cost(String shipmentId) {
        Objects.requireNonNull(shipmentId, "Shipment identifier is required");
        String identifier = shipmentId.strip();
        if (identifier.isEmpty()) {
            throw new IllegalArgumentException("Shipment identifier is empty");
        }
        Long amount = costs.get(identifier);
        if (amount == null) {
            throw new IllegalArgumentException("Unknown shipment: " + identifier);
        }
        return amount;
    }

    public long countAtLeast(long minimumCost) {
        long count = 0;
        for (long amount : costs.values()) {
            if (amount >= minimumCost) {
                count++;
            }
        }
        return count;
    }
}
