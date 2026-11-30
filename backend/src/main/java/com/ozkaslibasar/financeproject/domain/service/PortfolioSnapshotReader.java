package com.ozkaslibasar.financeproject.domain.service;

import com.ozkaslibasar.financeproject.domain.model.Portfolio;
import com.ozkaslibasar.financeproject.domain.model.PortfolioHolding;
import com.ozkaslibasar.financeproject.domain.model.PortfolioTransaction;
import com.ozkaslibasar.financeproject.domain.model.PriceHistory;
import com.ozkaslibasar.financeproject.domain.model.analytics.AssetInfo;
import com.ozkaslibasar.financeproject.domain.model.analytics.PortfolioSnapshot;
import com.ozkaslibasar.financeproject.domain.model.analytics.PriceSeries;
import com.ozkaslibasar.financeproject.domain.port.outbound.AssetMetadataPort;
import com.ozkaslibasar.financeproject.domain.port.outbound.PortfolioTransactionPort;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Values a portfolio's open holdings from stored transactions and daily price history. It is shared by the portfolio
 * analytics and risk use cases so both value holdings the same way. A price fetch failure is an empty series, and a
 * metadata failure leaves the symbol without a name or sector; neither is replaced by an estimate.
 */
public class PortfolioSnapshotReader {

    /** The single-user id used for every portfolio lookup. */
    static final String USER_ID = "default";
    /** The history range a snapshot is valued from. */
    public static final String SNAPSHOT_RANGE = "3mo";

    private final PortfolioTransactionPort transactionPort;
    private final AssetMetadataPort metadataPort;
    private final PriceRefreshService priceRefreshService;
    private final PortfolioLedgerService ledger;
    private final PortfolioAnalyticsCalculator calculator;

    public PortfolioSnapshotReader(PortfolioTransactionPort transactionPort, AssetMetadataPort metadataPort,
                                   PriceRefreshService priceRefreshService, PortfolioLedgerService ledger,
                                   PortfolioAnalyticsCalculator calculator) {
        this.transactionPort = transactionPort;
        this.metadataPort = metadataPort;
        this.priceRefreshService = priceRefreshService;
        this.ledger = ledger;
        this.calculator = calculator;
    }

    /** A new per-request series cache: one provider fetch per distinct symbol and range. */
    public Loader newLoader() {
        return new Loader();
    }

    public PortfolioSnapshot snapshot(Portfolio portfolio, Loader loader, Instant now) {
        return snapshot(portfolio, transactionPort.findByPortfolioIdAndUserId(portfolio.id(), USER_ID), loader, now);
    }

    public PortfolioSnapshot snapshot(Portfolio portfolio, List<PortfolioTransaction> transactions, Loader loader,
                                      Instant now) {
        List<PortfolioHolding> holdings = ledger.calculateHoldings(transactions);
        Map<String, PriceSeries> series = new HashMap<>();
        for (PortfolioHolding holding : holdings) {
            series.put(holding.symbol(), loader.series(holding.symbol(), holding.currency(), SNAPSHOT_RANGE));
        }
        return calculator.snapshot(portfolio.baseCurrency(), holdings, series, now);
    }

    /** Names and sectors for the snapshot's symbols; a failed or empty lookup leaves the symbol out. */
    public Map<String, AssetInfo> assetInfo(PortfolioSnapshot snapshot) {
        Map<String, AssetInfo> info = new HashMap<>();
        Set<String> looked = new HashSet<>();
        snapshot.holdings().forEach(h -> {
            if (!looked.add(h.symbol())) {
                return;
            }
            try {
                Optional<AssetMetadataPort.AssetMetadata> metadata = metadataPort.fetchMetadata(h.symbol());
                if (metadata != null && metadata.isPresent()) {
                    info.put(h.symbol(), new AssetInfo(metadata.get().name(), metadata.get().sector()));
                }
            } catch (RuntimeException e) {
                // metadata is optional evidence: leave sector and name unknown
            }
        });
        return info;
    }

    /** Per-request cache: one provider fetch per distinct symbol and range; a failure is an empty series. */
    public final class Loader {

        private record Fetched(TreeMap<LocalDate, BigDecimal> closes, Instant lastObservedAt) {
        }

        private final Map<String, Fetched> cache = new HashMap<>();

        private Loader() {
        }

        public PriceSeries series(String symbol, String currency, String range) {
            Fetched fetched = cache.computeIfAbsent(symbol + "|" + range, key -> fetch(symbol, range));
            return new PriceSeries(symbol, currency, fetched.closes(), fetched.lastObservedAt());
        }

        private Fetched fetch(String symbol, String range) {
            TreeMap<LocalDate, BigDecimal> closes = new TreeMap<>();
            Instant newest = null;
            try {
                List<PriceHistory> history = priceRefreshService.getFreshHistory(symbol, "1d", range);
                List<PriceHistory> sorted = history == null ? List.of() : history.stream()
                        .sorted(Comparator.comparing(PriceHistory::timestamp)).toList();
                for (PriceHistory row : sorted) {
                    closes.put(row.timestamp().toLocalDate(), row.close());
                    newest = row.timestampAsInstant();
                }
            } catch (RuntimeException e) {
                return new Fetched(new TreeMap<>(), null);
            }
            return new Fetched(closes, newest);
        }
    }
}
