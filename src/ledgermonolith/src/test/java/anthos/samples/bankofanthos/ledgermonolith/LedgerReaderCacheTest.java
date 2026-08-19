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

import java.util.LinkedList;

import com.google.common.cache.LoadingCache;
import com.google.common.util.concurrent.UncheckedExecutionException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.domain.Pageable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers the monolith's combined balance and history cache loader.
 */
class LedgerReaderCacheTest {

    private static final int CACHE_SIZE = 8;
    private static final int CACHE_MINUTES = 60;
    private static final int HISTORY_LIMIT = 25;
    private static final String LOCAL_ROUTING_NUM = "123456789";
    private static final String ACCOUNT_NUM = "1234567890";

    private LoadingCache<String, AccountInfo> cache;
    private LinkedList<Transaction> history;

    @Mock
    private TransactionRepository dbRepo;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        history = new LinkedList<>();
        cache = new LedgerReaderCache(dbRepo).initializeCache(CACHE_SIZE,
            CACHE_MINUTES, LOCAL_ROUTING_NUM, HISTORY_LIMIT);
    }

    @Test
    @DisplayName("Given an account with transactions, load its balance and "
        + "history for the local routing number")
    void loadsBalanceAndHistoryForLocalRoutingNumber() throws Exception {
        when(dbRepo.findBalance(ACCOUNT_NUM, LOCAL_ROUTING_NUM))
            .thenReturn(100L);
        when(dbRepo.findForAccount(eq(ACCOUNT_NUM), eq(LOCAL_ROUTING_NUM),
            any(Pageable.class))).thenReturn(history);

        AccountInfo info = cache.get(ACCOUNT_NUM);

        assertEquals(100L, info.getBalance());
        assertEquals(history, info.getTransactions());
    }

    @Test
    @DisplayName("Given an account with no transactions, load a zero balance")
    void loadsZeroBalanceForUnknownAccount() throws Exception {
        when(dbRepo.findBalance(ACCOUNT_NUM, LOCAL_ROUTING_NUM))
            .thenReturn(null);
        when(dbRepo.findForAccount(eq(ACCOUNT_NUM), eq(LOCAL_ROUTING_NUM),
            any(Pageable.class))).thenReturn(history);

        assertEquals(0L, cache.get(ACCOUNT_NUM).getBalance());
    }

    @Test
    @DisplayName("Given a history limit, request only that many transactions")
    void requestsHistoryUpToTheConfiguredLimit() throws Exception {
        when(dbRepo.findBalance(ACCOUNT_NUM, LOCAL_ROUTING_NUM))
            .thenReturn(100L);
        when(dbRepo.findForAccount(eq(ACCOUNT_NUM), eq(LOCAL_ROUTING_NUM),
            any(Pageable.class))).thenReturn(history);
        ArgumentCaptor<Pageable> pager =
            ArgumentCaptor.forClass(Pageable.class);

        cache.get(ACCOUNT_NUM);

        verify(dbRepo).findForAccount(eq(ACCOUNT_NUM), eq(LOCAL_ROUTING_NUM),
            pager.capture());
        assertEquals(HISTORY_LIMIT, pager.getValue().getPageSize());
        assertEquals(0, pager.getValue().getPageNumber());
    }

    @Test
    @DisplayName("Given a cached account, do not query the ledger again")
    void servesRepeatedReadsFromTheCache() throws Exception {
        when(dbRepo.findBalance(ACCOUNT_NUM, LOCAL_ROUTING_NUM))
            .thenReturn(100L);
        when(dbRepo.findForAccount(eq(ACCOUNT_NUM), eq(LOCAL_ROUTING_NUM),
            any(Pageable.class))).thenReturn(history);

        assertEquals(100L, cache.get(ACCOUNT_NUM).getBalance());
        assertEquals(100L, cache.get(ACCOUNT_NUM).getBalance());

        verify(dbRepo, times(1)).findBalance(ACCOUNT_NUM, LOCAL_ROUTING_NUM);
        assertEquals(1, cache.stats().hitCount());
    }

    @Test
    @DisplayName("Given an unreachable ledger, do not cache an account")
    void failsWithoutCachingWhenLedgerIsUnreachable() {
        when(dbRepo.findBalance(ACCOUNT_NUM, LOCAL_ROUTING_NUM))
            .thenThrow(new DataAccessResourceFailureException("unreachable"));

        assertThrows(UncheckedExecutionException.class,
            () -> cache.get(ACCOUNT_NUM));
        assertEquals(0, cache.size());
    }
}
