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
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.Claim;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.ResourceAccessException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Covers the monolith's read endpoints: the account they serve is the account
 * the caller's token authorizes, and cache failures are not served as data.
 */
class LedgerMonolithReadEndpointsTest {

    private static final String VERSION = "v0.2.0";
    private static final String PUBLIC_KEY_PATH = "path/";
    private static final String LOCAL_ROUTING_NUM = "123456789";
    private static final String ACCOUNT_ID = "1234567890";
    private static final String OTHER_ACCOUNT_ID = "9876543210";
    private static final String BEARER_TOKEN = "Bearer abc";
    private static final String TOKEN = "abc";
    private static final long BALANCE = 1000L;
    private static final long UNAVAILABLE_BALANCE = -1L;
    private static final String NOT_AUTHORIZED = "not authorized";

    private LedgerMonolithController controller;
    private LoadingCache<String, AccountInfo> cache;
    private AccountInfo accountInfo;
    private Deque<Transaction> history;

    @Mock
    private TransactionRepository dbRepo;
    @Mock
    private LedgerReader ledgerReader;
    @Mock
    private TransactionValidator transactionValidator;
    @Mock
    private JWTVerifier verifier;
    @Mock
    private DecodedJWT jwt;
    @Mock
    private Claim accountClaim;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        history = new LinkedList<>(List.of(mock(Transaction.class)));
        accountInfo = new AccountInfo(BALANCE, history);
        cache = cacheServing(accountInfo);
        controller = new LedgerMonolithController(PUBLIC_KEY_PATH, cache,
            verifier, dbRepo, transactionValidator, ledgerReader,
            LOCAL_ROUTING_NUM, VERSION);
    }

    private LoadingCache<String, AccountInfo> cacheServing(AccountInfo info) {
        return CacheBuilder.newBuilder().build(
            new CacheLoader<String, AccountInfo>() {
                @Override
                public AccountInfo load(String accountId) {
                    if (info == null) {
                        throw new ResourceAccessException("unreachable");
                    }
                    return info;
                }
            });
    }

    private void authorizeAs(String accountId) {
        when(verifier.verify(TOKEN)).thenReturn(jwt);
        when(jwt.getClaim(LedgerMonolithController.JWT_ACCOUNT_KEY))
            .thenReturn(accountClaim);
        when(accountClaim.asString()).thenReturn(accountId);
    }

    @Test
    @DisplayName("Given a token for the account, return its cached balance")
    void getBalanceReturnsCachedBalance() {
        authorizeAs(ACCOUNT_ID);

        ResponseEntity<?> response =
            controller.getBalance(BEARER_TOKEN, ACCOUNT_ID);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(BALANCE, response.getBody());
    }

    @Test
    @DisplayName("Given a token for another account, "
        + "refuse to return a balance")
    void getBalanceRejectsOtherAccounts() {
        authorizeAs(OTHER_ACCOUNT_ID);

        ResponseEntity<?> response =
            controller.getBalance(BEARER_TOKEN, ACCOUNT_ID);

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals(NOT_AUTHORIZED, response.getBody());
    }

    @Test
    @DisplayName("Given an unverifiable token, refuse to return a balance")
    void getBalanceRejectsUnverifiableToken() {
        when(verifier.verify(TOKEN))
            .thenThrow(new JWTVerificationException("bad token"));

        ResponseEntity<?> response =
            controller.getBalance(BEARER_TOKEN, ACCOUNT_ID);

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals(NOT_AUTHORIZED, response.getBody());
    }

    @Test
    @DisplayName("Given an unreachable ledger, "
        + "report a cache error instead of a balance")
    void getBalanceReportsCacheFailure() {
        controller = new LedgerMonolithController(PUBLIC_KEY_PATH,
            cacheServing(null), verifier, dbRepo, transactionValidator,
            ledgerReader, LOCAL_ROUTING_NUM, VERSION);
        authorizeAs(ACCOUNT_ID);

        ResponseEntity<?> response =
            controller.getBalance(BEARER_TOKEN, ACCOUNT_ID);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR,
            response.getStatusCode());
    }

    @Test
    @DisplayName("Given a token for the account, return its cached history")
    void getTransactionsReturnsCachedHistory() {
        authorizeAs(ACCOUNT_ID);

        ResponseEntity<?> response =
            controller.getTransactions(BEARER_TOKEN, ACCOUNT_ID);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertSame(history, response.getBody());
    }

    @Test
    @DisplayName("Given a token for another account, "
        + "refuse to return a history")
    void getTransactionsRejectsOtherAccounts() {
        authorizeAs(OTHER_ACCOUNT_ID);

        ResponseEntity<?> response =
            controller.getTransactions(BEARER_TOKEN, ACCOUNT_ID);

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals(NOT_AUTHORIZED, response.getBody());
    }

    @Test
    @DisplayName("Given an unverifiable token, refuse to return a history")
    void getTransactionsRejectsUnverifiableToken() {
        when(verifier.verify(TOKEN))
            .thenThrow(new JWTVerificationException("bad token"));

        ResponseEntity<?> response =
            controller.getTransactions(BEARER_TOKEN, ACCOUNT_ID);

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals(NOT_AUTHORIZED, response.getBody());
    }

    @Test
    @DisplayName("Given an unreachable ledger, "
        + "report a cache error instead of a history")
    void getTransactionsReportsCacheFailure() {
        controller = new LedgerMonolithController(PUBLIC_KEY_PATH,
            cacheServing(null), verifier, dbRepo, transactionValidator,
            ledgerReader, LOCAL_ROUTING_NUM, VERSION);
        authorizeAs(ACCOUNT_ID);

        ResponseEntity<?> response =
            controller.getTransactions(BEARER_TOKEN, ACCOUNT_ID);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR,
            response.getStatusCode());
    }

    @Test
    @DisplayName("Given a cached account, report its available balance")
    void getAvailableBalanceReadsTheCache() {
        assertEquals(BALANCE, controller.getAvailableBalance(ACCOUNT_ID));
    }

    @Test
    @DisplayName("Given an unreachable ledger, "
        + "report the balance as unavailable rather than zero")
    void getAvailableBalanceOnCacheFailure() {
        controller = new LedgerMonolithController(PUBLIC_KEY_PATH,
            cacheServing(null), verifier, dbRepo, transactionValidator,
            ledgerReader, LOCAL_ROUTING_NUM, VERSION);

        assertEquals(UNAVAILABLE_BALANCE,
            controller.getAvailableBalance(ACCOUNT_ID));
    }

    @Test
    @DisplayName("Report the configured version")
    void versionEndpoint() {
        ResponseEntity<?> response = controller.version();

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(VERSION, response.getBody());
    }

    @Test
    @DisplayName("Report readiness")
    void readinessEndpoint() {
        ResponseEntity<String> response = controller.readiness();

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(LedgerMonolithController.READINESS_CODE,
            response.getBody());
    }

    @Test
    @DisplayName("Given a live ledger reader, report healthy")
    void livenessWithLiveReader() {
        when(ledgerReader.isAlive()).thenReturn(true);

        assertEquals(HttpStatus.OK, controller.liveness().getStatusCode());
    }

    @Test
    @DisplayName("Given a dead ledger reader, report unhealthy")
    void livenessWithDeadReader() {
        when(ledgerReader.isAlive()).thenReturn(false);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR,
            controller.liveness().getStatusCode());
    }
}
