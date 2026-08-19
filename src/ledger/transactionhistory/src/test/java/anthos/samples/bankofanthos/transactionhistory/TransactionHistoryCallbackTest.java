/*
 * Copyright 2020, Google LLC.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package anthos.samples.bankofanthos.transactionhistory;

import java.util.Deque;
import java.util.LinkedList;
import java.util.List;

import com.auth0.jwt.JWTVerifier;
import com.google.common.cache.LoadingCache;

import io.micrometer.core.instrument.Clock;
import io.micrometer.core.lang.Nullable;
import io.micrometer.stackdriver.StackdriverConfig;
import io.micrometer.stackdriver.StackdriverMeterRegistry;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers the LedgerReader callback that keeps cached histories in step with
 * the ledger.
 */
class TransactionHistoryCallbackTest {

    private static final String VERSION = "v0.2.0";
    private static final String PUBLIC_KEY_PATH = "path/";
    private static final String LOCAL_ROUTING_NUM = "123456789";
    private static final String OTHER_ROUTING_NUM = "987654321";
    private static final String CACHED_ACCOUNT = "1234567890";
    private static final String OTHER_CACHED_ACCOUNT = "1111111111";
    private static final String UNCACHED_ACCOUNT = "9876543210";
    private static final int CACHE_SIZE = 8;
    private static final int CACHE_MINUTES = 60;
    private static final int HISTORY_LIMIT = 100;

    private LoadingCache<String, Deque<Transaction>> cache;
    private LedgerReaderCallback callback;

    @Mock
    private TransactionRepository dbRepo;
    @Mock
    private LedgerReader ledgerReader;
    @Mock
    private JWTVerifier verifier;
    @Mock
    private Clock clock;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        StackdriverMeterRegistry meterRegistry =
            new StackdriverMeterRegistry(new StackdriverConfig() {
                @Override
                public boolean enabled() {
                    return false;
                }

                @Override
                public String projectId() {
                    return "test";
                }

                @Override
                @Nullable
                public String get(String key) {
                    return null;
                }
            }, clock);

        cache = new TransactionCache(dbRepo).initializeCache(CACHE_SIZE,
            CACHE_MINUTES, LOCAL_ROUTING_NUM, HISTORY_LIMIT);
        new TransactionHistoryController(ledgerReader, meterRegistry, verifier,
            PUBLIC_KEY_PATH, cache, LOCAL_ROUTING_NUM, VERSION);

        ArgumentCaptor<LedgerReaderCallback> captor =
            ArgumentCaptor.forClass(LedgerReaderCallback.class);
        verify(ledgerReader).startWithCallback(captor.capture());
        callback = captor.getValue();
    }

    private Transaction transaction(String fromAccount, String fromRouting,
        String toAccount, String toRouting) {
        Transaction transaction = mock(Transaction.class);
        when(transaction.getFromAccountNum()).thenReturn(fromAccount);
        when(transaction.getFromRoutingNum()).thenReturn(fromRouting);
        when(transaction.getToAccountNum()).thenReturn(toAccount);
        when(transaction.getToRoutingNum()).thenReturn(toRouting);
        return transaction;
    }

    @Test
    @DisplayName("Given a debit from a cached account, "
        + "record it at the front of that account's history")
    void recordsSenderHistory() {
        cache.put(CACHED_ACCOUNT, new LinkedList<>());
        Transaction transaction = transaction(CACHED_ACCOUNT,
            LOCAL_ROUTING_NUM, UNCACHED_ACCOUNT, OTHER_ROUTING_NUM);

        callback.processTransaction(transaction);

        assertSame(transaction, cache.asMap().get(CACHED_ACCOUNT).getFirst());
    }

    @Test
    @DisplayName("Given a deposit to a cached account, "
        + "record it at the front of that account's history")
    void recordsRecipientHistory() {
        Transaction older = mock(Transaction.class);
        cache.put(CACHED_ACCOUNT, new LinkedList<>(List.of(older)));
        Transaction transaction = transaction(UNCACHED_ACCOUNT,
            OTHER_ROUTING_NUM, CACHED_ACCOUNT, LOCAL_ROUTING_NUM);

        callback.processTransaction(transaction);

        Deque<Transaction> history = cache.asMap().get(CACHED_ACCOUNT);
        assertEquals(2, history.size());
        assertSame(transaction, history.getFirst());
        assertSame(older, history.getLast());
    }

    @Test
    @DisplayName("Given a transfer between two cached accounts, "
        + "record it in both histories")
    void recordsBothSidesOfInternalTransfer() {
        cache.put(CACHED_ACCOUNT, new LinkedList<>());
        cache.put(OTHER_CACHED_ACCOUNT, new LinkedList<>());
        Transaction transaction = transaction(CACHED_ACCOUNT,
            LOCAL_ROUTING_NUM, OTHER_CACHED_ACCOUNT, LOCAL_ROUTING_NUM);

        callback.processTransaction(transaction);

        assertSame(transaction, cache.asMap().get(CACHED_ACCOUNT).getFirst());
        assertSame(transaction,
            cache.asMap().get(OTHER_CACHED_ACCOUNT).getFirst());
    }

    @Test
    @DisplayName("Given an account that is not cached, "
        + "do not add it to the cache")
    void ignoresUncachedAccounts() {
        callback.processTransaction(transaction(UNCACHED_ACCOUNT,
            LOCAL_ROUTING_NUM, CACHED_ACCOUNT, LOCAL_ROUTING_NUM));

        assertFalse(cache.asMap().containsKey(UNCACHED_ACCOUNT));
        assertFalse(cache.asMap().containsKey(CACHED_ACCOUNT));
    }

    @Test
    @DisplayName("Given a transaction at another bank, "
        + "leave cached histories untouched")
    void ignoresOtherRoutingNumbers() {
        cache.put(CACHED_ACCOUNT, new LinkedList<>());

        callback.processTransaction(transaction(CACHED_ACCOUNT,
            OTHER_ROUTING_NUM, CACHED_ACCOUNT, OTHER_ROUTING_NUM));

        assertEquals(0, cache.asMap().get(CACHED_ACCOUNT).size());
    }

    @Test
    @DisplayName("Given a history at the limit, drop the oldest transaction")
    void dropsOldestTransactionBeyondHistoryLimit() {
        LinkedList<Transaction> history = new LinkedList<>();
        for (int i = 0; i < HISTORY_LIMIT; i++) {
            history.add(mock(Transaction.class));
        }
        Transaction oldest = history.getLast();
        cache.put(CACHED_ACCOUNT, history);
        Transaction transaction = transaction(CACHED_ACCOUNT,
            LOCAL_ROUTING_NUM, UNCACHED_ACCOUNT, OTHER_ROUTING_NUM);

        callback.processTransaction(transaction);

        Deque<Transaction> updated = cache.asMap().get(CACHED_ACCOUNT);
        assertEquals(HISTORY_LIMIT, updated.size());
        assertSame(transaction, updated.getFirst());
        assertFalse(updated.contains(oldest));
    }
}
