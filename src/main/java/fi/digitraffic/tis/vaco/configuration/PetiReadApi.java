package fi.digitraffic.tis.vaco.configuration;

import jakarta.validation.constraints.NotBlank;

public record PetiReadApi(@NotBlank String sourceUrl) {

    public String sourceUrlWithTransportMode(String transportMode) {
        return sourceUrl + "?transportModes=" + transportMode;
    }
}
