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

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTVerifier;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.SignatureVerificationException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Covers generation of the JWT verifier used to authorize every request.
 */
class JWTVerifierGeneratorTest {

    private static final int KEY_SIZE = 2048;
    private static final String ACCOUNT_ID = "1234567890";

    @TempDir
    Path keyDir;

    private JWTVerifierGenerator generator;
    private KeyPair keyPair;

    @BeforeEach
    void setUp() throws Exception {
        generator = new JWTVerifierGenerator();
        KeyPairGenerator keyPairGenerator =
            KeyPairGenerator.getInstance("RSA");
        keyPairGenerator.initialize(KEY_SIZE);
        keyPair = keyPairGenerator.generateKeyPair();
    }

    private Path writePublicKey(KeyPair pair) throws Exception {
        String encoded = Base64.getMimeEncoder()
            .encodeToString(pair.getPublic().getEncoded());
        Path keyPath = keyDir.resolve("publickey");
        Files.writeString(keyPath, "-----BEGIN PUBLIC KEY-----\n"
            + encoded + "\n-----END PUBLIC KEY-----\n");
        return keyPath;
    }

    private String tokenSignedWith(KeyPair pair) {
        return JWT.create()
            .withClaim("acct", ACCOUNT_ID)
            .sign(Algorithm.RSA256((RSAPublicKey) pair.getPublic(),
                (RSAPrivateKey) pair.getPrivate()));
    }

    @Test
    @DisplayName("Given a PEM public key, "
        + "accept a token signed by the matching private key")
    void verifiesTokenSignedByMatchingKey() throws Exception {
        JWTVerifier verifier = generator.generateJWTVerifier(
            writePublicKey(keyPair).toString());

        assertEquals(ACCOUNT_ID, verifier.verify(tokenSignedWith(keyPair))
            .getClaim("acct").asString());
    }

    @Test
    @DisplayName("Given a token signed by another key, reject it")
    void rejectsTokenSignedByAnotherKey() throws Exception {
        JWTVerifier verifier = generator.generateJWTVerifier(
            writePublicKey(keyPair).toString());
        KeyPairGenerator keyPairGenerator =
            KeyPairGenerator.getInstance("RSA");
        keyPairGenerator.initialize(KEY_SIZE);
        String forged = tokenSignedWith(keyPairGenerator.generateKeyPair());

        assertThrows(SignatureVerificationException.class,
            () -> verifier.verify(forged));
    }

    @Test
    @DisplayName("Given a missing public key file, "
        + "fail instead of starting unauthenticated")
    void failsWhenPublicKeyIsMissing() {
        String missing = keyDir.resolve("absent").toString();

        assertThrows(JWTVerifierGenerator.GenerateKeyException.class,
            () -> generator.generateJWTVerifier(missing));
    }

    @Test
    @DisplayName("Given a public key file that is not a key, "
        + "fail instead of starting unauthenticated")
    void failsWhenPublicKeyIsMalformed() throws Exception {
        Path keyPath = keyDir.resolve("publickey");
        Files.writeString(keyPath, "-----BEGIN PUBLIC KEY-----\n"
            + "bm90IGEga2V5\n-----END PUBLIC KEY-----\n");

        assertThrows(JWTVerifierGenerator.GenerateKeyException.class,
            () -> generator.generateJWTVerifier(keyPath.toString()));
    }
}
