package fi.digitraffic.tis.vaco.http;

import fi.digitraffic.tis.vaco.api.model.queue.CreateEntryRequest;
import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Requires an {@code https} URL when the request carries credentials. VACO does not send credentials over
 * {@code http}. The validator reports the violation on the {@code url} property. A URL that VACO cannot
 * download is valid here, because {@link DownloadableUrl} reports it.
 */
@Target({ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = { CredentialsRequireHttps.Validator.class })
public @interface CredentialsRequireHttps {

    String message() default "credentials require an https:// URL, VACO does not send credentials over http://";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<CredentialsRequireHttps, CreateEntryRequest> {

        @Override
        public boolean isValid(CreateEntryRequest value, ConstraintValidatorContext context) {
            if (value == null || value.credentials() == null || value.url() == null) {
                return true;
            }
            boolean http;
            try {
                http = "http".equalsIgnoreCase(FeedUrls.toDownloadableUri(value.url()).getScheme());
            } catch (IllegalArgumentException _) {
                return true;
            }
            if (!http) {
                return true;
            }
            context.disableDefaultConstraintViolation();
            context.buildConstraintViolationWithTemplate(context.getDefaultConstraintMessageTemplate())
                .addPropertyNode("url")
                .addConstraintViolation();
            return false;
        }
    }
}
