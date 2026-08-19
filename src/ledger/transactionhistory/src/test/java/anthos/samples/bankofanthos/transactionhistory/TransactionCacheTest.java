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

import com.google.common.cache.LoadingCache;
import com.google.common.util.concurrent.UncheckedExecutionException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.data.domain.Pageable;
import org.springframework.web.client.ResourceAccessException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TransactionCacheTest {

    private static final int CACHE_SIZE = 8;
    private static final int CACHE_MINUTES = 60;
    private static final int HISTORY_LIMIT = 5;
    private static final String LOCAL_ROUTING_NUM = "123456789";
    private static final String ACCOUNT_NUM = "1234567890";

    private LoadingCache<String, Deque<Transaction>> cache;

    @Mock
    private TransactionRepository dbRepo;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        cache = new TransactionCache(dbRepo).initializeCache(CACHE_SIZE,
            CACHE_MINUTES, LOCAL_ROUTING_NUM, HISTORY_LIMIT);
    }

    private LinkedList<Transaction> ledgerHistory() {
        LinkedList<Transaction> history = new LinkedList<>();
        history.add(mock(Transaction.class));
        return history;
    }

    @Test
    @DisplayName("Given an account, load its history for the local routing "
        + "number, capped at the configured history limit")
    void loadsHistoryForLocalRoutingNumber() throws Exception {
        LinkedList<Transaction> history = ledgerHistory();
        when(dbRepo.findForAccount(ACCOUNT_NUM, LOCAL_ROUTING_NUM,
            Pageable.ofSize(HISTORY_LIMIT))).thenReturn(history);

        assertEquals(history, cache.get(ACCOUNT_NUM));

        ArgumentCaptor<Pageable> pager =
            ArgumentCaptor.forClass(Pageable.class);
        verify(dbRepo).findForAccount(eq(ACCOUNT_NUM), eq(LOCAL_ROUTING_NUM),
            pager.capture());
        assertEquals(0, pager.getValue().getPageNumber());
        assertEquals(HISTORY_LIMIT, pager.getValue().getPageSize());
    }

    @Test
    @DisplayName("Given a cached history, do not query the ledger again")
    void servesRepeatedReadsFromTheCache() throws Exception {
        LinkedList<Transaction> history = ledgerHistory();
        when(dbRepo.findForAccount(ACCOUNT_NUM, LOCAL_ROUTING_NUM,
            Pageable.ofSize(HISTORY_LIMIT))).thenReturn(history);

        assertEquals(history, cache.get(ACCOUNT_NUM));
        assertEquals(history, cache.get(ACCOUNT_NUM));

        verify(dbRepo, times(1)).findForAccount(ACCOUNT_NUM, LOCAL_ROUTING_NUM,
            Pageable.ofSize(HISTORY_LIMIT));
        assertEquals(1, cache.stats().hitCount());
    }

    @Test
    @DisplayName("Given an unreachable ledger, do not cache a history")
    void failsWithoutCachingWhenLedgerIsUnreachable() {
        when(dbRepo.findForAccount(any(), any(), any()))
            .thenThrow(new ResourceAccessException("unreachable"));

        assertThrows(UncheckedExecutionException.class,
            () -> cache.get(ACCOUNT_NUM));
        assertEquals(0, cache.size());
    }
}
