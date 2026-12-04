package fi.digitraffic.tis.vaco.configuration;

/**
 * Trivore ID settings. Without an issuer VACO accepts no Trivore ID tokens.
 *
 * @param issuerUri Issuer of the Trivore ID tokens to accept.
 * @param uiClientId Id of the Trivore ID client of the VACO UI. Without it VACO accepts no Trivore ID user tokens.
 * @param adminGroupId Id of the Trivore ID group whose members get the VACO admin role.
 */
public record Trivore(String issuerUri, String uiClientId, String adminGroupId) {

    public boolean enabled() {
        return isSet(issuerUri);
    }

    /**
     * @return true when the settings name the issuer, the UI client and the admin group
     */
    public boolean userLoginEnabled() {
        return enabled() && isSet(uiClientId) && isSet(adminGroupId);
    }

    private static boolean isSet(String value) {
        return value != null && !value.isBlank();
    }
}
