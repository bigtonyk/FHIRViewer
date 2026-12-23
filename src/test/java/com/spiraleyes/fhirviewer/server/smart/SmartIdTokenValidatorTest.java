package com.spiraleyes.fhirviewer.server.smart;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Date;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.OctetSequenceKey;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.OctetSequenceKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

/**
 * ID-token validation: signature, issuer, audience, expiry, and nonce.
 * Tokens are signed with throwaway RSA keys generated in-test — no fixture
 * carries a real credential.
 */
class SmartIdTokenValidatorTest {

    private static final String ISSUER = "https://auth.example.com";
    private static final String CLIENT = "public-client";
    private static final String NONCE = "nonce-123";

    @Test
    @DisplayName("A well-formed token validates and yields its claims")
    void validTokenYieldsClaims() throws Exception {
        RSAKey key = new RSAKeyGenerator(2048).keyID("k1").generate();
        String token = signed(key, ISSUER, CLIENT, NONCE, minutesFromNow(5));

        JWTClaimsSet claims = SmartIdTokenValidator.validate(
                token, ISSUER, CLIENT, NONCE, List.of((JWK) key.toPublicJWK()));

        assertEquals("patient-user", claims.getSubject());
    }

    @Test
    @DisplayName("An unsigned token is rejected, not decoded as identity")
    void unsignedTokenIsRejected() throws Exception {
        // alg=none compact form built by hand: a PlainJWT would serialize the
        // same way, and this avoids depending on another Nimbus entry point.
        String header = base64Url("{\"alg\":\"none\"}");
        String payload = base64Url("{\"iss\":\"" + ISSUER + "\",\"sub\":\"s\",\"aud\":\"" + CLIENT
                + "\",\"exp\":" + (System.currentTimeMillis() / 1000 + 300)
                + ",\"nonce\":\"" + NONCE + "\"}");
        String token = header + "." + payload + ".";

        SmartAuthorizationException failure = assertThrows(SmartAuthorizationException.class,
                () -> SmartIdTokenValidator.validate(token, ISSUER, CLIENT, NONCE, List.of()));
        assertEquals(SmartAuthorizationException.Kind.ID_TOKEN_INVALID, failure.kind());
    }

    @Test
    @DisplayName("A token signed by an unknown key is rejected")
    void unknownKeyIsRejected() throws Exception {
        RSAKey signer = new RSAKeyGenerator(2048).keyID("k1").generate();
        RSAKey other = new RSAKeyGenerator(2048).keyID("k2").generate();
        String token = signed(signer, ISSUER, CLIENT, NONCE, minutesFromNow(5));

        assertThrows(SmartAuthorizationException.class, () -> SmartIdTokenValidator.validate(
                token, ISSUER, CLIENT, NONCE, List.of((JWK) other.toPublicJWK())));
    }

    @Test
    @DisplayName("Wrong issuer, audience, nonce, or expiry is rejected")
    void wrongClaimsAreRejected() throws Exception {
        RSAKey key = new RSAKeyGenerator(2048).keyID("k1").generate();
        List<JWK> keys = List.of((JWK) key.toPublicJWK());

        String wrongIssuer = signed(key, "https://other.example.com", CLIENT, NONCE,
                minutesFromNow(5));
        assertThrows(SmartAuthorizationException.class, () -> SmartIdTokenValidator.validate(
                wrongIssuer, ISSUER, CLIENT, NONCE, keys));

        String wrongAudience = signed(key, ISSUER, "other-client", NONCE, minutesFromNow(5));
        assertThrows(SmartAuthorizationException.class, () -> SmartIdTokenValidator.validate(
                wrongAudience, ISSUER, CLIENT, NONCE, keys));

        String wrongNonce = signed(key, ISSUER, CLIENT, "other-nonce", minutesFromNow(5));
        assertThrows(SmartAuthorizationException.class, () -> SmartIdTokenValidator.validate(
                wrongNonce, ISSUER, CLIENT, NONCE, keys));

        String expired = signed(key, ISSUER, CLIENT, NONCE, minutesFromNow(-10));
        SmartAuthorizationException failure = assertThrows(SmartAuthorizationException.class,
                () -> SmartIdTokenValidator.validate(expired, ISSUER, CLIENT, NONCE, keys));
        assertTrue(failure.getMessage().contains("expired"), failure.getMessage());
    }

    @Test
    @DisplayName("A token issued in the future or not yet valid is rejected")
    void timeClaimsAreChecked() throws Exception {
        RSAKey key = new RSAKeyGenerator(2048).keyID("k1").generate();
        List<JWK> keys = List.of((JWK) key.toPublicJWK());

        String future = signedAt(key, new Date(System.currentTimeMillis() + 10 * 60_000L),
                null, CLIENT, NONCE);
        SmartAuthorizationException issued = assertThrows(SmartAuthorizationException.class,
                () -> SmartIdTokenValidator.validate(future, ISSUER, CLIENT, NONCE, keys));
        assertTrue(issued.getMessage().contains("future"), issued.getMessage());

        String notYet = signedAt(key, new Date(), new Date(System.currentTimeMillis()
                + 10 * 60_000L), CLIENT, NONCE);
        SmartAuthorizationException nbf = assertThrows(SmartAuthorizationException.class,
                () -> SmartIdTokenValidator.validate(notYet, ISSUER, CLIENT, NONCE, keys));
        assertTrue(nbf.getMessage().contains("not valid yet"), nbf.getMessage());
    }

    @Test
    @DisplayName("A token with several audiences needs a matching azp")
    void multipleAudiencesNeedAuthorizedParty() throws Exception {
        RSAKey key = new RSAKeyGenerator(2048).keyID("k1").generate();
        List<JWK> keys = List.of((JWK) key.toPublicJWK());
        JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(ISSUER)
                .subject("patient-user").audience(List.of(CLIENT, "another-client"))
                .expirationTime(minutesFromNow(5)).issueTime(new Date())
                .claim("nonce", NONCE).build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256)
                .keyID(key.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(key));

        assertThrows(SmartAuthorizationException.class, () -> SmartIdTokenValidator.validate(
                jwt.serialize(), ISSUER, CLIENT, NONCE, keys));
    }

    @Test
    @DisplayName("A symmetric JWKS key cannot verify an identity token")
    void symmetricKeyIsIgnored() throws Exception {
        OctetSequenceKey secret = new OctetSequenceKeyGenerator(256).keyID("k1").generate();
        String token = signedWithHmac(secret);

        SmartAuthorizationException failure = assertThrows(SmartAuthorizationException.class,
                () -> SmartIdTokenValidator.validate(token, ISSUER, CLIENT, NONCE,
                        List.of((JWK) secret)));
        assertTrue(failure.getMessage().contains("signature"), failure.getMessage());
    }

    @Test
    @DisplayName("No nonce is required when no OIDC scope requested one")
    void nullNonceSkipsCheck() throws Exception {
        RSAKey key = new RSAKeyGenerator(2048).keyID("k1").generate();
        String token = signed(key, ISSUER, CLIENT, NONCE, minutesFromNow(5));

        JWTClaimsSet claims = SmartIdTokenValidator.validate(token, ISSUER, CLIENT, null,
                List.of((JWK) key.toPublicJWK()));
        assertEquals("patient-user", claims.getSubject());
    }

    @Test
    @DisplayName("No key set means unverifiable, not valid")
    void missingJwksIsUnverifiable() throws Exception {
        RSAKey key = new RSAKeyGenerator(2048).keyID("k1").generate();
        String token = signed(key, ISSUER, CLIENT, NONCE, minutesFromNow(5));

        assertThrows(SmartAuthorizationException.class, () -> SmartIdTokenValidator.validate(
                token, ISSUER, CLIENT, NONCE, null));
        assertThrows(SmartAuthorizationException.class, () -> SmartIdTokenValidator.validate(
                token, ISSUER, CLIENT, NONCE, List.of()));
    }

    @Test
    @DisplayName("Garbage is not a token")
    void garbageIsNotAToken() {
        assertThrows(SmartAuthorizationException.class, () -> SmartIdTokenValidator.validate(
                "not-a-jwt", ISSUER, CLIENT, NONCE, List.of()));
        assertThrows(SmartAuthorizationException.class, () -> SmartIdTokenValidator.validate(
                "  ", ISSUER, CLIENT, NONCE, List.of()));
    }

    private static String signed(RSAKey key, String issuer, String audience, String nonce,
            Date expiry) throws Exception {
        return signedAt(key, new Date(), null, issuer, audience, nonce, expiry);
    }

    private static String signedAt(RSAKey key, Date issuedAt, Date notBefore, String audience,
            String nonce) throws Exception {
        return signedAt(key, issuedAt, notBefore, ISSUER, audience, nonce, minutesFromNow(5));
    }

    private static String signedAt(RSAKey key, Date issuedAt, Date notBefore, String issuer,
            String audience, String nonce, Date expiry) throws Exception {
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder().issuer(issuer)
                .subject("patient-user").audience(audience).expirationTime(expiry)
                .issueTime(issuedAt).claim("nonce", nonce);
        if (notBefore != null) {
            builder.notBeforeTime(notBefore);
        }
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(),
                builder.build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private static String signedWithHmac(OctetSequenceKey key) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(ISSUER).subject("patient-user")
                .audience(CLIENT).expirationTime(minutesFromNow(5)).issueTime(new Date())
                .claim("nonce", NONCE).build();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.HS256).keyID(key.getKeyID()).build(), claims);
        jwt.sign(new com.nimbusds.jose.crypto.MACSigner(key));
        return jwt.serialize();
    }

    private static Date minutesFromNow(int minutes) {
        return new Date(System.currentTimeMillis() + minutes * 60_000L);
    }

    private static String base64Url(String text) {
        return java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
