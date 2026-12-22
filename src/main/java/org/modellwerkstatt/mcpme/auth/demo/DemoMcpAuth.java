package org.modellwerkstatt.mcpme.auth.demo;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.joda.time.LocalDate;
import org.modellwerkstatt.mcpme.auth.IMcpAuth;
import org.modellwerkstatt.mcpme.auth.McpServerAddress;

import java.io.IOException;

/**
 * Keine Anmeldung: Ein Request gilt für den konfigurierten Benutzer der Anwendung, oder für den, den er im
 * Header X-Demo-User nennt. Geprüft wird der Name hier nicht; ob die Anwendung ihn annimmt, entscheidet
 * ihr AppUI Module (isAuthenticated). Wer den Server erreicht, arbeitet mit den Rechten jedes Benutzers,
 * den die Anwendung so annimmt. Nur für Entwicklung, Tests und Vorführungen.
 */
public class DemoMcpAuth implements IMcpAuth {

    /** Der Header, mit dem ein Request einen anderen Benutzer nennt als den konfigurierten. */
    public static final String USER_HEADER = "X-Demo-User";

    private final String user;

    /**
     * @param user Benutzername der Anwendung für Requests, die keinen eigenen nennen
     */
    public DemoMcpAuth(String user) {
        if (user == null || user.isBlank()) {
            throw new IllegalArgumentException("DemoMcpAuth needs a user name.");
        }
        this.user = user.trim();
    }

    @Override
    public String getName() {
        return "Demo";
    }

    @Override
    public LocalDate getNullOrCredentialExpirationDate() {
        return null;
    }

    /**
     * Clients fragen vor dem ersten Aufruf nach Angaben zur Anmeldung. Die Antwort 404 sagt ihnen, dass
     * es hier keine gibt.
     */
    @Override
    public boolean handleOwnPath(String path, HttpServletRequest request, HttpServletResponse response,
                                 McpServerAddress address) throws IOException {
        if (path.startsWith("/.well-known/")) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return true;
        }
        return false;
    }

    @Override
    public String authenticate(HttpServletRequest request, HttpServletResponse response, McpServerAddress address) {
        String named = request.getHeader(USER_HEADER);
        return named == null || named.isBlank() ? user : named.trim();
    }

    @Override
    public String toString() {
        return getName() + " (NO sign-in, an appinstance runs as user '" + user + "' or as the user named in the "
                + "header " + USER_HEADER + "; for development only)";
    }
}
