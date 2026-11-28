package com.cuentasclaras.security;

import com.cuentasclaras.exception.BusinessException;
import com.cuentasclaras.exception.SystemException;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Collections;

/**
 * Verifica un ID token de Google contra las llaves públicas de Google.
 * Valida firma, vigencia, emisor (accounts.google.com) y que el "aud" sea
 * nuestro Client ID. Devuelve los datos del usuario tomados del token firmado.
 */
@Component
@Slf4j
public class GoogleTokenVerifier {

    @Value("${app.security.google.client-id:}")
    private String clientId;

    private GoogleIdTokenVerifier verifier;

    @PostConstruct
    void init() {
        if (clientId == null || clientId.isBlank()) {
            log.warn("GOOGLE_CLIENT_ID no está configurado. El login y registro con Google " +
                    "rechazarán todos los tokens hasta que se configure.");
        }
        this.verifier = new GoogleIdTokenVerifier.Builder(new NetHttpTransport(), GsonFactory.getDefaultInstance())
                .setAudience(Collections.singletonList(clientId))
                .build();
    }

    /**
     * Verifica el idToken y devuelve los datos del usuario. Lanza BusinessException
     * si el token es inválido, expiró o su audiencia no corresponde a nuestro Client ID.
     */
    public GoogleUserInfo verify(String idTokenString) {
        if (clientId == null || clientId.isBlank())
            throw new SystemException("El inicio de sesión con Google no está configurado en el servidor");

        if (idTokenString == null || idTokenString.isBlank())
            throw new BusinessException("El idToken de Google es obligatorio");

        GoogleIdToken idToken;
        try {
            idToken = verifier.verify(idTokenString);
        } catch (Exception e) {
            // No se filtra el detalle del token al log para no exponer datos sensibles
            log.warn("No fue posible verificar el ID token de Google: {}", e.getMessage());
            throw new BusinessException("No fue posible validar el token de Google");
        }

        if (idToken == null)
            throw new BusinessException("El token de Google es inválido o no corresponde a esta aplicación");

        GoogleIdToken.Payload payload = idToken.getPayload();
        String[] names = resolveNames(
                (String) payload.get("given_name"),
                (String) payload.get("family_name"),
                (String) payload.get("name"),
                payload.getEmail());
        return new GoogleUserInfo(
                payload.getEmail(),
                Boolean.TRUE.equals(payload.getEmailVerified()),
                names[0],
                names[1],
                payload.getSubject()
        );
    }

    /**
     * Google no siempre envía given_name/family_name (cuentas con un solo nombre, cuentas
     * de marca o perfiles sin apellido). Las columnas name y last_name son NOT NULL, así que
     * un apellido nulo hacía fallar el INSERT con 500. Se completa desde el claim "name"
     * o, en último caso, desde el correo; el apellido puede quedar vacío.
     */
    static String[] resolveNames(String givenName, String familyName, String fullName, String email) {
        String given = blankToNull(givenName);
        String family = blankToNull(familyName);
        String full = blankToNull(fullName);

        if (given == null && full != null) {
            int idx = full.indexOf(' ');
            given = idx > 0 ? full.substring(0, idx) : full;
            if (family == null && idx > 0) family = blankToNull(full.substring(idx + 1));
        }
        if (family == null && given != null && full != null
                && full.length() > given.length() && full.startsWith(given + " ")) {
            family = blankToNull(full.substring(given.length() + 1));
        }
        if (given == null && email != null) {
            int at = email.indexOf('@');
            given = at > 0 ? email.substring(0, at) : email;
        }
        if (given == null) given = "Usuario";
        if (family == null) family = "";

        return new String[]{truncate(given, 250), truncate(family, 250)};
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String truncate(String value, int max) {
        return value.length() > max ? value.substring(0, max) : value;
    }
}
