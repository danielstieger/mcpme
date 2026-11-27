package org.modellwerkstatt.mcpme.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.joda.time.LocalDate;

import java.io.IOException;

/**
 * Die Anmeldung am MCP-Server. Der Kern von mcpme kennt nur diese Schnittstelle: Er fragt bei jedem
 * Request, für welchen Benutzer der Anwendung er gilt, und weiß nichts über Token, OAuth oder feste
 * Benutzer. Wie die Anmeldung abläuft, bestimmt die Implementierung (auth.entraid, auth.demo).
 *
 * Genau eine Implementierung steht als eigener Baustein in der Konfiguration der Anwendung,
 * üblicherweise in einer Section, die nur Kennungen und Geheimnisse enthält.
 */
public interface IMcpAuth {

    /** Kurzer Name für Protokoll und Meldungen. */
    String getName();

    /** Ablaufdatum eines Geheimnisses der Anmeldung, oder null. */
    LocalDate getNullOrCredentialExpirationDate();

    /**
     * Beantwortet Requests an Adressen, die zur Anmeldung gehören und nicht zum MCP-Endpunkt, etwa
     * Angaben für Clients oder eine vermittelte Anmeldung.
     *
     * @param path Pfad innerhalb der Webanwendung, etwa "/.well-known/oauth-protected-resource"
     * @return true, wenn der Request damit beantwortet ist
     */
    boolean handleOwnPath(String path, HttpServletRequest request, HttpServletResponse response,
                          McpServerAddress address) throws IOException;

    /**
     * Stellt fest, für welchen Benutzer der Anwendung ein Request an den MCP-Endpunkt gilt.
     *
     * @return der Benutzername, oder null, wenn der Request abgelehnt ist; die Antwort an den Client
     *         (etwa 401 mit dem Hinweis, wo er sich anmeldet) ist dann schon geschrieben
     */
    String authenticate(HttpServletRequest request, HttpServletResponse response, McpServerAddress address)
            throws IOException;
}
