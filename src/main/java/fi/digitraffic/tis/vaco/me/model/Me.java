package fi.digitraffic.tis.vaco.me.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.annotation.JsonSerialize;
import fi.digitraffic.tis.vaco.company.model.Company;
import jakarta.annotation.Nullable;
import org.immutables.value.Value;

import java.util.Set;

@Value.Immutable
@JsonSerialize(as = ImmutableMe.class)
@JsonDeserialize(as = ImmutableMe.class)
public interface Me {
    @Value.Parameter
    Set<Company> companies();

    /**
     * Roles of the caller, from the authorities of the token. Absent in an answer that is not about the caller.
     */
    @Nullable
    @JsonInclude(JsonInclude.Include.NON_NULL)
    Set<String> roles();
}
