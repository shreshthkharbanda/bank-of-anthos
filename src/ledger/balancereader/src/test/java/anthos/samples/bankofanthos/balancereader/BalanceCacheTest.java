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

import com.google.common.cache.LoadingCache;
import com.google.common.util.concurrent.UncheckedExecutionException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.dao.DataAccessResourceFailureException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BalanceCacheTest {

    private static final int CACHE_SIZE = 8;
    private static final String LOCAL_ROUTING_NUM = "123456789";
    private static final String ACCOUNT_NUM = "1234567890";

    private LoadingCache<String, Long> cache;

    @Mock
    private TransactionRepository dbRepo;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        cache = new BalanceCache(dbRepo)
            .initializeCache(CACHE_SIZE, LOCAL_ROUTING_NUM);
    }

    @Test
    @DisplayName("Given an account with transactions, "
        + "load its balance for the local routing number")
    void loadsBalanceForLocalRoutingNumber() throws Exception {
        when(dbRepo.findBalance(ACCOUNT_NUM, LOCAL_ROUTING_NUM))
            .thenReturn(100L);

        assertEquals(100L, cache.get(ACCOUNT_NUM));
    }

    @Test
    @DisplayName("Given an account with no transactions, load a zero balance")
    void loadsZeroBalanceForUnknownAccount() throws Exception {
        when(dbRepo.findBalance(ACCOUNT_NUM, LOCAL_ROUTING_NUM))
            .thenReturn(null);

        assertEquals(0L, cache.get(ACCOUNT_NUM));
    }

    @Test
    @DisplayName("Given a cached balance, do not query the ledger again")
    void servesRepeatedReadsFromTheCache() throws Exception {
        when(dbRepo.findBalance(ACCOUNT_NUM, LOCAL_ROUTING_NUM))
            .thenReturn(100L);

        assertEquals(100L, cache.get(ACCOUNT_NUM));
        assertEquals(100L, cache.get(ACCOUNT_NUM));

        verify(dbRepo, times(1)).findBalance(ACCOUNT_NUM, LOCAL_ROUTING_NUM);
        assertEquals(1, cache.stats().hitCount());
    }

    @Test
    @DisplayName("Given an unreachable ledger, do not cache a balance")
    void failsWithoutCachingWhenLedgerIsUnreachable() {
        when(dbRepo.findBalance(ACCOUNT_NUM, LOCAL_ROUTING_NUM))
            .thenThrow(new DataAccessResourceFailureException("unreachable"));

        assertThrows(UncheckedExecutionException.class,
            () -> cache.get(ACCOUNT_NUM));
        assertEquals(0, cache.size());
    }
}
