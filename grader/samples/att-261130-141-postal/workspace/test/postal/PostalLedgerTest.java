package postal;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PostalLedgerTest {
    @Test
    void readsRecordedZeroCost() {
        PostalLedger ledger = new PostalLedger();

        ledger.load("점검가|0");

        assertEquals(0L, ledger.cost("점검가"));
    }
}
