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

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Covers the transaction record as it is deserialized from a request body.
 */
class TransactionTest {

    private static final String FROM_ACCOUNT = "1234567890";
    private static final String FROM_ROUTING = "123456789";
    private static final String TO_ACCOUNT = "9876543210";
    private static final String TO_ROUTING = "987654321";
    private static final String UUID = "352b9b40-3ff5-4d4f-9e9a-1a2b3c4d5e6f";
    private static final int AMOUNT = 12345;

    private ObjectMapper mapper;

    @BeforeEach
    void setUp() {
        mapper = new ObjectMapper();
    }

    private Transaction fromJson(String json) throws Exception {
        return mapper.readValue(json, Transaction.class);
    }

    private String requestBody(String uuidField) {
        return String.format("{\"fromAccountNum\": \"%s\","
            + "\"fromRoutingNum\": \"%s\","
            + "\"toAccountNum\": \"%s\","
            + "\"toRoutingNum\": \"%s\","
            + "\"amount\": %d%s}",
            FROM_ACCOUNT, FROM_ROUTING, TO_ACCOUNT, TO_ROUTING, AMOUNT,
            uuidField);
    }

    @Test
    @DisplayName("Given a transaction request body, "
        + "expose every field of the ledger record")
    void readsEveryFieldFromTheRequestBody() throws Exception {
        Transaction transaction = fromJson(
            requestBody(String.format(",\"uuid\": \"%s\"", UUID)));

        assertEquals(FROM_ACCOUNT, transaction.getFromAccountNum());
        assertEquals(FROM_ROUTING, transaction.getFromRoutingNum());
        assertEquals(TO_ACCOUNT, transaction.getToAccountNum());
        assertEquals(TO_ROUTING, transaction.getToRoutingNum());
        assertEquals(AMOUNT, transaction.getAmount().intValue());
        assertEquals(UUID, transaction.getRequestUuid());
        assertEquals(0L, transaction.getTransactionId());
    }

    @Test
    @DisplayName("Given a request without a uuid, "
        + "report an empty uuid rather than null")
    void reportsEmptyUuidWhenAbsent() throws Exception {
        assertEquals("", fromJson(requestBody("")).getRequestUuid());
    }

    @Test
    @DisplayName("Given a transaction, "
        + "render the amount in dollars with two decimal places")
    void rendersAmountInDollars() throws Exception {
        Transaction transaction = fromJson(requestBody(""));

        assertEquals(String.format("%s->$123.45->%s",
            FROM_ACCOUNT, TO_ACCOUNT), transaction.toString());
    }
}
