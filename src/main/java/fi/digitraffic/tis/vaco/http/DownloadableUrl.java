package fi.digitraffic.tis.vaco.http;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Requires a feed URL that VACO can download, see {@link FeedUrls#toDownloadableUri(String)}.
 * A {@code null} value is valid. Add {@code @NotNull} to reject it.
 */
@Target({ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = { DownloadableUrl.Validator.class })
public @interface DownloadableUrl {

    String message() default "must be an http:// or https:// URL with a host";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<DownloadableUrl, String> {

        @Override
        public boolean isValid(String value, ConstraintValidatorContext context) {
            if (value == null) {
                return true;
            }
            try {
                FeedUrls.toDownloadableUri(value);
                return true;
            } catch (IllegalArgumentException _) {
                return false;
            }
        }
    }
}
