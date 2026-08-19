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
import org.springframework.transaction.CannotCreateTransactionException;

import static anthos.samples.bankofanthos.ledgermonolith.ExceptionMessages.EXCEPTION_MESSAGE_DUPLICATE_TRANSACTION;
import static anthos.samples.bankofanthos.ledgermonolith.ExceptionMessages.EXCEPTION_MESSAGE_INSUFFICIENT_BALANCE;
import static anthos.samples.bankofanthos.ledgermonolith.ExceptionMessages.EXCEPTION_MESSAGE_WHEN_AUTHORIZATION_HEADER_NULL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers the monolith's transaction submission endpoint: who may move money,
 * how much, and how often.
 */
class LedgerMonolithAddTransactionTest {

    private static final String VERSION = "v0.2.0";
    private static final String PUBLIC_KEY_PATH = "path/";
    private static final String LOCAL_ROUTING_NUM = "123456789";
    private static final String OTHER_ROUTING_NUM = "987654321";
    private static final String ACCOUNT_ID = "1234567890";
    private static final String TO_ACCOUNT_ID = "9876543210";
    private static final String BEARER_TOKEN = "Bearer abc";
    private static final String TOKEN = "abc";
    private static final String REQUEST_UUID = "request-uuid";
    private static final long TRANSACTION_ID = 7L;
    private static final long BALANCE = 1000L;
    private static final int AMOUNT = 100;
    private static final int UNAFFORDABLE_AMOUNT = 5000;

    private LedgerMonolithController controller;
    private LoadingCache<String, AccountInfo> cache;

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
    @Mock
    private Transaction transaction;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        cache = CacheBuilder.newBuilder().build(
            new CacheLoader<String, AccountInfo>() {
                @Override
                public AccountInfo load(String accountId) {
                    return new AccountInfo(BALANCE, new LinkedList<>());
                }
            });
        controller = new LedgerMonolithController(PUBLIC_KEY_PATH, cache,
            verifier, dbRepo, transactionValidator, ledgerReader,
            LOCAL_ROUTING_NUM, VERSION);

        when(verifier.verify(TOKEN)).thenReturn(jwt);
        when(jwt.getClaim(LedgerMonolithController.JWT_ACCOUNT_KEY))
            .thenReturn(accountClaim);
        when(accountClaim.asString()).thenReturn(ACCOUNT_ID);

        when(transaction.getRequestUuid()).thenReturn(REQUEST_UUID);
        when(transaction.getTransactionId()).thenReturn(TRANSACTION_ID);
        when(transaction.getFromAccountNum()).thenReturn(ACCOUNT_ID);
        when(transaction.getFromRoutingNum()).thenReturn(LOCAL_ROUTING_NUM);
        when(transaction.getToAccountNum()).thenReturn(TO_ACCOUNT_ID);
        when(transaction.getToRoutingNum()).thenReturn(OTHER_ROUTING_NUM);
        when(transaction.getAmount()).thenReturn(AMOUNT);
    }

    @Test
    @DisplayName("Given an affordable transaction from the authenticated "
        + "account, validate it and write it to the ledger")
    void addTransactionWritesToTheLedger() {
        ResponseEntity<?> response =
            controller.addTransaction(BEARER_TOKEN, transaction);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        verify(transactionValidator).validateTransaction(LOCAL_ROUTING_NUM,
            ACCOUNT_ID, transaction);
        verify(dbRepo).save(transaction);
    }

    @Test
    @DisplayName("Given a transaction sent from another bank, "
        + "write it without checking a local balance")
    void addTransactionSkipsBalanceCheckForExternalSenders() {
        when(transaction.getFromRoutingNum()).thenReturn(OTHER_ROUTING_NUM);
        when(transaction.getAmount()).thenReturn(UNAFFORDABLE_AMOUNT);

        ResponseEntity<?> response =
            controller.addTransaction(BEARER_TOKEN, transaction);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        verify(dbRepo).save(transaction);
    }

    @Test
    @DisplayName("Given an amount over the sender's balance, "
        + "refuse the transaction and write nothing")
    void addTransactionRejectsInsufficientBalance() {
        when(transaction.getAmount()).thenReturn(UNAFFORDABLE_AMOUNT);

        ResponseEntity<?> response =
            controller.addTransaction(BEARER_TOKEN, transaction);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals(EXCEPTION_MESSAGE_INSUFFICIENT_BALANCE,
            response.getBody());
        verify(dbRepo, never()).save(any(Transaction.class));
    }

    @Test
    @DisplayName("Given a request uuid already written, "
        + "refuse the replay and write it only once")
    void addTransactionRejectsDuplicateRequest() {
        controller.addTransaction(BEARER_TOKEN, transaction);

        ResponseEntity<?> response =
            controller.addTransaction(BEARER_TOKEN, transaction);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals(EXCEPTION_MESSAGE_DUPLICATE_TRANSACTION,
            response.getBody());
        verify(dbRepo).save(transaction);
    }

    @Test
    @DisplayName("Given no Authorization header, refuse the transaction")
    void addTransactionRejectsMissingAuthorizationHeader() {
        ResponseEntity<?> response =
            controller.addTransaction(null, transaction);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals(EXCEPTION_MESSAGE_WHEN_AUTHORIZATION_HEADER_NULL,
            response.getBody());
        verify(dbRepo, never()).save(any(Transaction.class));
    }

    @Test
    @DisplayName("Given an unverifiable token, refuse the transaction")
    void addTransactionRejectsUnverifiableToken() {
        when(verifier.verify(TOKEN))
            .thenThrow(new JWTVerificationException("bad token"));

        ResponseEntity<?> response =
            controller.addTransaction(BEARER_TOKEN, transaction);

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals(LedgerMonolithController.UNAUTHORIZED_CODE,
            response.getBody());
        verify(dbRepo, never()).save(any(Transaction.class));
    }

    @Test
    @DisplayName("Given a transaction the validator rejects, "
        + "report the validation error and write nothing")
    void addTransactionRejectsInvalidTransaction() {
        String message = "sender not authenticated";
        doThrow(new IllegalArgumentException(message))
            .when(transactionValidator)
            .validateTransaction(LOCAL_ROUTING_NUM, ACCOUNT_ID, transaction);

        ResponseEntity<?> response =
            controller.addTransaction(BEARER_TOKEN, transaction);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals(message, response.getBody());
        verify(dbRepo, never()).save(any(Transaction.class));
    }

    @Test
    @DisplayName("Given an unreachable ledger database, "
        + "report a server error rather than accepting the transaction")
    void addTransactionReportsLedgerFailure() {
        when(dbRepo.save(transaction))
            .thenThrow(new CannotCreateTransactionException("unreachable"));

        ResponseEntity<?> response =
            controller.addTransaction(BEARER_TOKEN, transaction);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR,
            response.getStatusCode());
    }

    @Test
    @DisplayName("Given a bare token without the Bearer prefix, "
        + "still verify and accept it")
    void addTransactionAcceptsBareToken() {
        ResponseEntity<?> response =
            controller.addTransaction(TOKEN, transaction);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        verify(dbRepo).save(transaction);
    }

    @Test
    @DisplayName("Given a duplicate uuid from a rejected transaction, "
        + "do not treat the retry as a replay")
    void rejectedTransactionIsNotCachedAsWritten() {
        when(transaction.getAmount()).thenReturn(UNAFFORDABLE_AMOUNT);
        controller.addTransaction(BEARER_TOKEN, transaction);
        when(transaction.getAmount()).thenReturn(AMOUNT);

        ResponseEntity<?> response =
            controller.addTransaction(BEARER_TOKEN, transaction);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        verify(dbRepo).save(transaction);
    }

    @Test
    @DisplayName("Given a local sender, fund-check only the sender's account")
    void balanceCheckReadsSenderAccountOnly() {
        controller.addTransaction(BEARER_TOKEN, transaction);

        assertEquals(1, cache.asMap().size());
        assertEquals(BALANCE, cache.asMap().get(ACCOUNT_ID).getBalance());
    }
}
