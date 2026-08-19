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

package anthos.samples.bankofanthos.ledgermonolith;

import java.util.Deque;
import java.util.LinkedList;
import java.util.List;

import com.auth0.jwt.JWTVerifier;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;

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
 * Covers the LedgerReader callback that keeps the monolith's combined balance
 * and history cache in step with the ledger.
 */
class LedgerMonolithCallbackTest {

    private static final String VERSION = "v0.2.0";
    private static final String PUBLIC_KEY_PATH = "path/";
    private static final String LOCAL_ROUTING_NUM = "123456789";
    private static final String OTHER_ROUTING_NUM = "987654321";
    private static final String CACHED_ACCOUNT = "1234567890";
    private static final String OTHER_CACHED_ACCOUNT = "1111111111";
    private static final String UNCACHED_ACCOUNT = "9876543210";
    private static final long BALANCE = 1000L;
    private static final long OTHER_BALANCE = 250L;
    private static final int AMOUNT = 100;
    private static final int HISTORY_LIMIT = 100;

    private LoadingCache<String, AccountInfo> cache;
    private LedgerReaderCallback callback;

    @Mock
    private TransactionRepository dbRepo;
    @Mock
    private LedgerReader ledgerReader;
    @Mock
    private TransactionValidator transactionValidator;
    @Mock
    private JWTVerifier verifier;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        // The callback must only ever touch accounts already in the cache, so
        // loading one is a test failure rather than a fallback.
        cache = CacheBuilder.newBuilder().build(
            new CacheLoader<String, AccountInfo>() {
                @Override
                public AccountInfo load(String accountId) {
                    throw new AssertionError(
                        "unexpected cache load for " + accountId);
                }
            });
        new LedgerMonolithController(PUBLIC_KEY_PATH, cache, verifier, dbRepo,
            transactionValidator, ledgerReader, LOCAL_ROUTING_NUM, VERSION);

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

    private void cacheAccount(String accountId, long balance,
        Deque<Transaction> history) {
        cache.put(accountId, new AccountInfo(balance, history));
    }

    @Test
    @DisplayName("Given a debit from a cached account, "
        + "subtract the amount and record the transaction")
    void debitsSenderAccount() {
        cacheAccount(CACHED_ACCOUNT, BALANCE, new LinkedList<>());
        Transaction transaction = transaction(CACHED_ACCOUNT,
            LOCAL_ROUTING_NUM, UNCACHED_ACCOUNT, OTHER_ROUTING_NUM);

        callback.processTransaction(transaction);

        AccountInfo info = cache.asMap().get(CACHED_ACCOUNT);
        assertEquals(BALANCE - AMOUNT, info.getBalance());
        assertSame(transaction, info.getTransactions().getFirst());
    }

    @Test
    @DisplayName("Given a deposit to a cached account, "
        + "add the amount and record the transaction ahead of older ones")
    void creditsRecipientAccount() {
        Transaction older = mock(Transaction.class);
        cacheAccount(CACHED_ACCOUNT, BALANCE,
            new LinkedList<>(List.of(older)));
        Transaction transaction = transaction(UNCACHED_ACCOUNT,
            OTHER_ROUTING_NUM, CACHED_ACCOUNT, LOCAL_ROUTING_NUM);

        callback.processTransaction(transaction);

        AccountInfo info = cache.asMap().get(CACHED_ACCOUNT);
        assertEquals(BALANCE + AMOUNT, info.getBalance());
        assertSame(transaction, info.getTransactions().getFirst());
        assertSame(older, info.getTransactions().getLast());
    }

    @Test
    @DisplayName("Given a transfer between two cached accounts, "
        + "move the amount from one to the other")
    void movesAmountBetweenCachedAccounts() {
        cacheAccount(CACHED_ACCOUNT, BALANCE, new LinkedList<>());
        cacheAccount(OTHER_CACHED_ACCOUNT, OTHER_BALANCE, new LinkedList<>());
        Transaction transaction = transaction(CACHED_ACCOUNT,
            LOCAL_ROUTING_NUM, OTHER_CACHED_ACCOUNT, LOCAL_ROUTING_NUM);

        callback.processTransaction(transaction);

        assertEquals(BALANCE - AMOUNT,
            cache.asMap().get(CACHED_ACCOUNT).getBalance());
        assertEquals(OTHER_BALANCE + AMOUNT,
            cache.asMap().get(OTHER_CACHED_ACCOUNT).getBalance());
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
        + "leave the cached account untouched")
    void ignoresOtherRoutingNumbers() {
        cacheAccount(CACHED_ACCOUNT, BALANCE, new LinkedList<>());

        callback.processTransaction(transaction(CACHED_ACCOUNT,
            OTHER_ROUTING_NUM, CACHED_ACCOUNT, OTHER_ROUTING_NUM));

        AccountInfo info = cache.asMap().get(CACHED_ACCOUNT);
        assertEquals(BALANCE, info.getBalance());
        assertEquals(0, info.getTransactions().size());
    }

    @Test
    @DisplayName("Given a history at the limit, drop the oldest transaction")
    void dropsOldestTransactionBeyondHistoryLimit() {
        LinkedList<Transaction> history = new LinkedList<>();
        for (int i = 0; i < HISTORY_LIMIT; i++) {
            history.add(mock(Transaction.class));
        }
        Transaction oldest = history.getLast();
        cacheAccount(CACHED_ACCOUNT, BALANCE, history);
        Transaction transaction = transaction(CACHED_ACCOUNT,
            LOCAL_ROUTING_NUM, UNCACHED_ACCOUNT, OTHER_ROUTING_NUM);

        callback.processTransaction(transaction);

        Deque<Transaction> updated =
            cache.asMap().get(CACHED_ACCOUNT).getTransactions();
        assertEquals(HISTORY_LIMIT, updated.size());
        assertSame(transaction, updated.getFirst());
        assertFalse(updated.contains(oldest));
    }
}
