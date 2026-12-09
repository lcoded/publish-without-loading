package fanout.domain;

import java.util.Objects;
import java.util.Set;

/**
 * What a load tells us about an engagement.
 *
 * @param version          template version the engagement is on
 * @param declinedVersions versions the customer declined for this engagement
 * @param revision         grows every time the engagement changes. Assumed to be exposed by
 *                         the engagement system; it lets a late result lose to a newer one.
 */
public record TemplateState(String templateId, String version, Set<String> declinedVersions, long revision) {

    public TemplateState {
        Objects.requireNonNull(templateId, "templateId");
        Objects.requireNonNull(version, "version");
        declinedVersions = Set.copyOf(declinedVersions);
    }

    /** An engagement that has declined nothing. */
    public TemplateState(String templateId, String version, long revision) {
        this(templateId, version, Set.of(), revision);
    }
}
