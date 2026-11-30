package postal;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

final class PostalCostParser {
    Map<String, Long> parse(String content) {
        Objects.requireNonNull(content, "Ledger content is required");
        Map<String, Long> result = new LinkedHashMap<>();
        String[] lines = content.split("\\R", -1);
        for (int index = 0; index < lines.length; index++) {
            String line = lines[index].strip();
            if (line.isEmpty()) {
                continue;
            }
            String[] fields = line.split("\\|", -1);
            if (fields.length != 2) {
                throw invalidRow(index);
            }
            String identifier = fields[0].strip();
            if (identifier.isEmpty()) {
                throw invalidRow(index);
            }
            long amount = parseAmount(fields[1]);
            if (result.putIfAbsent(identifier, amount) != null) {
                throw new IllegalArgumentException("Duplicate shipment: " + identifier);
            }
        }
        return result;
    }

    long parseAmount(String value) {
        long amount = Long.parseLong(value.strip());
        if (amount < 0) {
            throw new IllegalArgumentException("Cost must not be negative");
        }
        return amount;
    }

    private IllegalArgumentException invalidRow(int index) {
        return new IllegalArgumentException("Invalid ledger row: " + (index + 1));
    }
}
