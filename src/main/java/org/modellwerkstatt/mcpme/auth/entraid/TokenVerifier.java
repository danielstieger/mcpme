package org.modellwerkstatt.mcpme.auth.entraid;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.TypeRef;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * Prüft die Zugriffstoken, mit denen sich ein Client ausweist. Der Server stellt selbst keine Token
 * aus; er vertraut einem Aussteller (etwa Entra ID) und prüft Signatur, Aussteller, Audience und
 * Ablauf. Die Schlüssel holt er beim Aussteller ab.
 */
public final class TokenVerifier {

    /** Das Token wird nicht angenommen; der Text ist für das Protokoll und den Client. */
    public static final class Rejected extends Exception {
        public Rejected(String message) {
            super(message);
        }
    }

    /** Liefert zu einem geprüften Token den Benutzernamen der Anwendung. */
    public interface UserLookup {
        String retrieveUser(String accessToken, Map<String, Object> claims) throws IOException;
    }

    private final UserLookup userLookup;
    private final String issuer;
    private final List<String> audiences;
    private DefaultJWTProcessor<SecurityContext> processor;
    private Map<String, Object> issuerMetadata;

    /**
     * @param issuer     Aussteller der Zugriffstoken, wie er im Token steht
     * @param audiences  zulässige Werte für die Audience der Token
     * @param userLookup woher der Benutzername zu einem geprüften Token kommt
     */
    public TokenVerifier(String issuer, List<String> audiences, UserLookup userLookup) {
        this.issuer = issuer;
        this.audiences = audiences;
        this.userLookup = userLookup;
    }

    /** Prüft das Token bei jedem Aufruf und liefert den Benutzernamen dazu. */
    public String userOf(String token) throws Rejected {
        JWTClaimsSet claims;
        try {
            claims = processor().process(token, null);
        } catch (Exception e) {
            throw new Rejected("token not accepted: " + e.getMessage());
        }
        if (!issuer.equals(claims.getIssuer())) {
            throw new Rejected("token issued by '" + claims.getIssuer() + "', expected '" + issuer + "'");
        }
        boolean forThisServer = false;
        for (String audience : claims.getAudience()) {
            forThisServer |= audiences.contains(audience);
        }
        if (!forThisServer) {
            throw new Rejected("token is for " + claims.getAudience() + ", expected one of " + audiences);
        }
        if (claims.getExpirationTime() == null || claims.getExpirationTime().before(new Date())) {
            throw new Rejected("token expired");
        }
        try {
            return userLookup.retrieveUser(token, claims.getClaims());
        } catch (Exception e) {
            throw new Rejected("user name could not be determined: " + e.getMessage());
        }
    }

    /** Die Angaben des Ausstellers über sich selbst (OpenID-Konfiguration), einmal geholt. */
    public synchronized Map<String, Object> issuerMetadata() throws Exception {
        if (issuerMetadata == null) {
            String base = issuer.endsWith("/") ? issuer.substring(0, issuer.length() - 1) : issuer;
            HttpResponse<String> response = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create(base + "/.well-known/openid-configuration")).build(),
                    HttpResponse.BodyHandlers.ofString());
            issuerMetadata = McpJsonDefaults.getMapper().readValue(response.body(),
                    new TypeRef<Map<String, Object>>() {
                    });
        }
        return issuerMetadata;
    }

    /** Der Prüfer entsteht beim ersten Token; die Schlüssel des Ausstellers hält und erneuert die Bibliothek. */
    private synchronized DefaultJWTProcessor<SecurityContext> processor() throws Exception {
        if (processor == null) {
            Map<String, Object> metadata = issuerMetadata();
            Object jwksUri = metadata.get("jwks_uri");
            if (!(jwksUri instanceof String)) {
                throw new IllegalStateException("issuer metadata of " + issuer + " has no jwks_uri");
            }
            JWKSource<SecurityContext> keys = JWKSourceBuilder.create(URI.create((String) jwksUri).toURL()).build();
            DefaultJWTProcessor<SecurityContext> created = new DefaultJWTProcessor<>();
            created.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.RS256, keys));
            processor = created;
        }
        return processor;
    }
}
