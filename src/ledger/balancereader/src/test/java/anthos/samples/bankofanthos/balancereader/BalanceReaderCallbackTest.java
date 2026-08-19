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

package anthos.samples.bankofanthos.balancereader;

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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers the LedgerReader callback that keeps cached balances in step with
 * the ledger.
 */
class BalanceReaderCallbackTest {

    private static final String VERSION = "v0.2.0";
    private static final String LOCAL_ROUTING_NUM = "123456789";
    private static final String OTHER_ROUTING_NUM = "987654321";
    private static final String CACHED_ACCOUNT = "1234567890";
    private static final String OTHER_CACHED_ACCOUNT = "1111111111";
    private static final String UNCACHED_ACCOUNT = "9876543210";
    private static final int CACHE_SIZE = 8;
    private static final long BALANCE = 100L;
    private static final int AMOUNT = 25;

    private LoadingCache<String, Long> cache;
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

        cache = new BalanceCache(dbRepo)
            .initializeCache(CACHE_SIZE, LOCAL_ROUTING_NUM);
        new BalanceReaderController(ledgerReader, verifier, meterRegistry,
            cache, LOCAL_ROUTING_NUM, VERSION);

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
        when(transaction.getAmount()).thenReturn(AMOUNT);
        return transaction;
    }

    @Test
    @DisplayName("Given a debit from a cached account, "
        + "subtract the amount from its cached balance")
    void debitsSenderBalance() {
        cache.put(CACHED_ACCOUNT, BALANCE);

        callback.processTransaction(transaction(CACHED_ACCOUNT,
            LOCAL_ROUTING_NUM, UNCACHED_ACCOUNT, OTHER_ROUTING_NUM));

        assertEquals(BALANCE - AMOUNT, cache.asMap().get(CACHED_ACCOUNT));
    }

    @Test
    @DisplayName("Given a deposit to a cached account, "
        + "add the amount to its cached balance")
    void creditsRecipientBalance() {
        cache.put(CACHED_ACCOUNT, BALANCE);

        callback.processTransaction(transaction(UNCACHED_ACCOUNT,
            OTHER_ROUTING_NUM, CACHED_ACCOUNT, LOCAL_ROUTING_NUM));

        assertEquals(BALANCE + AMOUNT, cache.asMap().get(CACHED_ACCOUNT));
    }

    @Test
    @DisplayName("Given a transfer between two cached accounts, "
        + "move the amount between their cached balances")
    void movesBalanceBetweenCachedAccounts() {
        cache.put(CACHED_ACCOUNT, BALANCE);
        cache.put(OTHER_CACHED_ACCOUNT, BALANCE);

        callback.processTransaction(transaction(CACHED_ACCOUNT,
            LOCAL_ROUTING_NUM, OTHER_CACHED_ACCOUNT, LOCAL_ROUTING_NUM));

        assertEquals(BALANCE - AMOUNT, cache.asMap().get(CACHED_ACCOUNT));
        assertEquals(BALANCE + AMOUNT,
            cache.asMap().get(OTHER_CACHED_ACCOUNT));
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
        + "leave cached balances untouched")
    void ignoresOtherRoutingNumbers() {
        cache.put(CACHED_ACCOUNT, BALANCE);

        callback.processTransaction(transaction(CACHED_ACCOUNT,
            OTHER_ROUTING_NUM, CACHED_ACCOUNT, OTHER_ROUTING_NUM));

        assertEquals(BALANCE, cache.asMap().get(CACHED_ACCOUNT));
    }
}
