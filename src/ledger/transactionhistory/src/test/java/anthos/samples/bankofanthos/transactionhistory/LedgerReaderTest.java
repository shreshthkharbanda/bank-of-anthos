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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.web.client.ResourceAccessException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LedgerReaderTest {

    private static final long STARTING_TRANSACTION_ID = -1;
    private static final int POLL_MS = 1;

    private LedgerReader ledgerReader;
    private List<Transaction> processed;

    @Mock
    private TransactionRepository dbRepo;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        ledgerReader = new LedgerReader(dbRepo, POLL_MS);
        processed = new ArrayList<>();
    }

    private LedgerReaderCallback recordingCallback() {
        return transaction -> processed.add(transaction);
    }

    private Transaction transactionWithId(long transactionId) {
        Transaction transaction = mock(Transaction.class);
        when(transaction.getTransactionId()).thenReturn(transactionId);
        return transaction;
    }

    @Test
    @DisplayName("Given a null callback, refuse to start")
    void startWithCallbackRejectsNullCallback() {
        assertThrows(IllegalStateException.class,
            () -> ledgerReader.startWithCallback(null));
        verify(dbRepo, never()).latestTransactionId();
    }

    @Test
    @DisplayName("Given existing transactions, start after the latest one")
    void initSeeksToLatestTransactionId() {
        when(dbRepo.latestTransactionId()).thenReturn(42L);

        ledgerReader.initWithCallback(recordingCallback());

        assertEquals(42L, ledgerReader.getLatestProcessedTransactionId());
    }

    @Test
    @DisplayName("Given an empty ledger, start at the beginning of the ledger")
    void initSeeksToStartWhenLedgerIsEmpty() {
        when(dbRepo.latestTransactionId()).thenReturn(null);

        ledgerReader.initWithCallback(recordingCallback());

        assertEquals(STARTING_TRANSACTION_ID,
            ledgerReader.getLatestProcessedTransactionId());
    }

    @Test
    @DisplayName("Given an unreachable ledger at init, "
        + "start at the beginning of the ledger")
    void initSeeksToStartWhenLedgerIsUnreachable() {
        when(dbRepo.latestTransactionId())
            .thenThrow(new ResourceAccessException("unreachable"));

        ledgerReader.initWithCallback(recordingCallback());

        assertEquals(STARTING_TRANSACTION_ID,
            ledgerReader.getLatestProcessedTransactionId());
    }

    @Test
    @DisplayName("Given new transactions in the ledger, "
        + "process each one in order and advance the latest id")
    void pollOnceProcessesNewTransactions() {
        when(dbRepo.latestTransactionId()).thenReturn(1L, 3L);
        Transaction second = transactionWithId(2L);
        Transaction third = transactionWithId(3L);
        when(dbRepo.findLatest(1L)).thenReturn(Arrays.asList(second, third));

        ledgerReader.initWithCallback(recordingCallback());
        assertTrue(ledgerReader.pollOnce());

        assertEquals(Arrays.asList(second, third), processed);
        assertEquals(3L, ledgerReader.getLatestProcessedTransactionId());
    }

    @Test
    @DisplayName("Given no new transactions, do not read the ledger")
    void pollOnceIsANoopWhenLedgerIsUnchanged() {
        when(dbRepo.latestTransactionId()).thenReturn(7L);

        ledgerReader.initWithCallback(recordingCallback());
        assertTrue(ledgerReader.pollOnce());

        verify(dbRepo, never()).findLatest(anyLong());
        assertTrue(processed.isEmpty());
        assertEquals(7L, ledgerReader.getLatestProcessedTransactionId());
    }

    @Test
    @DisplayName("Given a ledger that went backwards, stop polling")
    void pollOnceStopsWhenLedgerIsOutOfSync() {
        when(dbRepo.latestTransactionId()).thenReturn(7L, 3L);

        ledgerReader.initWithCallback(recordingCallback());
        assertFalse(ledgerReader.pollOnce());

        verify(dbRepo, never()).findLatest(anyLong());
        assertEquals(7L, ledgerReader.getLatestProcessedTransactionId());
    }

    @Test
    @DisplayName("Given an unreachable ledger, keep polling without processing")
    void pollOnceKeepsGoingWhenLedgerIsUnreachable() {
        when(dbRepo.latestTransactionId()).thenReturn(7L)
            .thenThrow(new DataAccessResourceFailureException("unreachable"));

        ledgerReader.initWithCallback(recordingCallback());
        assertTrue(ledgerReader.pollOnce());

        verify(dbRepo, never()).findLatest(anyLong());
        assertEquals(7L, ledgerReader.getLatestProcessedTransactionId());
    }

    @Test
    @DisplayName("Given no background thread, report healthy")
    void isAliveBeforeStart() {
        assertTrue(ledgerReader.isAlive());
    }

    @Test
    @DisplayName("Given a ledger that goes out of sync, "
        + "the background thread stops and the reader reports unhealthy")
    void backgroundThreadDiesWhenLedgerIsOutOfSync() throws Exception {
        when(dbRepo.latestTransactionId()).thenReturn(7L, 3L);

        ledgerReader.startWithCallback(recordingCallback());

        long deadline = System.currentTimeMillis() + 5000;
        while (ledgerReader.isAlive() && System.currentTimeMillis() < deadline) {
            Thread.sleep(POLL_MS);
        }
        assertFalse(ledgerReader.isAlive());
    }
}
