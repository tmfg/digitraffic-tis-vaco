package fi.digitraffic.tis.vaco.ui.model;

import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.annotation.JsonSerialize;
import org.immutables.value.Value;

@Value.Immutable
@JsonSerialize(as = ImmutableBootstrap.class)
@JsonDeserialize(as = ImmutableBootstrap.class)
public interface Bootstrap {
    @Value.Parameter
    String environment();

    @Value.Parameter
    String baseUrl();

    @Value.Parameter
    String tenantId();

    @Value.Parameter
    String clientId();

    @Value.Parameter
    String buildInfo();

    /**
     * Login provider of the UI, {@code entra} or {@code trivore}.
     */
    @Value.Parameter
    String authProvider();

    /**
     * Issuer of the Trivore ID tokens, empty when VACO trusts no Trivore ID issuer.
     */
    @Value.Parameter
    String trivoreAuthority();

    /**
     * Trivore ID client id of the UI, empty when the Trivore ID user login is off.
     */
    @Value.Parameter
    String trivoreClientId();
}
