package vn.eco;

import com.zaxxer.hikari.HikariConfig;
import org.sqlite.SQLiteDataSource;
import java.util.*;
import java.util.concurrent.*;
import static vn.eco.Ledger.Op.*;

public class LedgerCheck {
    @org.junit.jupiter.api.Test
    void compactAmounts() {
        assert Ledger.parse("1k") == 100_000;
        assert Ledger.parse("1.1M") == 110_000_000;
        assert Ledger.parse("1.25b") == 125_000_000_000L;
        assert Ledger.parse("40t") == Ledger.MAX;
        for (String bad : List.of("1kk", "1e3k", "-1M", "40.01T", "99999999999999t"))
            assert Ledger.parse(bad) == -1;
        assert Ledger.money(99_999).equals("999.99");
        assert Ledger.money(100_000).equals("1K");
        assert Ledger.money(99_999_999).equals("999.99K");
        assert Ledger.money(110_000_000).equals("1.1M");
        assert Ledger.money(110_000_000_000L).equals("1.1B");
        assert Ledger.money(Ledger.MAX).equals("40T");
    }

    @org.junit.jupiter.api.Test
    void transfersRespectLimitsAndConserveMoney() throws Exception {
        var cfg = new HikariConfig();
        var source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite::memory:");
        cfg.setDataSource(source);
        cfg.setMaximumPoolSize(1);
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        for (String bad : List.of("-1", "NaN", "Infinity", "1e5", "1.001", "40000000000000.01"))
            assert Ledger.parse(bad) == -1;
        assert Ledger.parse("0.01") == 1;
        try (var db = new Ledger(cfg, false)) {
            db.remember(a, "Alice");
            db.remember(b, "Bob");
            assert db.find("BOB").equals(b);
            db.remember(b, "Steve");
            assert db.find("Bob") == null;
            assert db.find("steve").equals(b);
            db.change(GIVE, a, null, 110);
            db.change(TAKE, a, null, 10);
            assert db.change(PAY, a, a, 1).error() == Ledger.Error.SELF;
            assert db.change(TAKE, a, null, -10).error() == Ledger.Error.INVALID;
            db.change(SET, b, null, Ledger.MAX);
            assert db.change(PAY, a, b, 1).error() == Ledger.Error.LIMIT;
            assert db.lookup(a) == 100 && db.lookup(b) == Ledger.MAX;
            db.change(RESET, b, null, 0);
            try (var executor = Executors.newFixedThreadPool(8)) {
                var results = executor.invokeAll(Collections.nCopies(160, (Callable<Ledger.Result>) () -> db.change(PAY, a, b, 1)));
                int success = 0;
                for (var result : results) {
                    var error = result.get().error();
                    if (error == null) success++;
                    else assert error == Ledger.Error.FUNDS;
                }
                assert success == 100;
                assert db.lookup(a) == 0 && db.lookup(b) == 100;
            }
        }
    }
}
