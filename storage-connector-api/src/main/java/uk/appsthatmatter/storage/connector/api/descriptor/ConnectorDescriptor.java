package uk.appsthatmatter.storage.connector.api.descriptor;

import uk.appsthatmatter.storage.connector.api.ConnectorApi;
import uk.appsthatmatter.storage.connector.api.config.ConfigSchema;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.internal.Json;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

import static uk.appsthatmatter.storage.connector.api.internal.Identifiers.requireId;

/**
 * Everything a host needs to show, configure and check a connector before opening it.
 *
 * @param id              stable identifier, lower case with hyphens, for example {@code azure-blob}
 * @param version         the connector's own semantic version
 * @param apiVersion      the {@link ConnectorApi#VERSION} it was built against
 * @param icon            a lucide icon name
 * @param presets         at least one preset; the first is the default
 * @param options         non-secret connection settings
 * @param credentialKinds ways of supplying secrets; empty when the connector only uses identities
 * @param identityModes   ambient identities the connector can use, for example {@code aws-default-chain}.
 *                        {@code host} means the host's own filesystem identity.
 */
public record ConnectorDescriptor(String id, String version, String apiVersion, String displayName, String icon,
                                  List<Preset> presets, ConnectorCapabilities capabilities, ConfigSchema options,
                                  List<CredentialKind> credentialKinds, List<String> identityModes) {
    private static final Pattern SEMVER = Pattern.compile(
            "\\d+\\.\\d+\\.\\d+(?:-[0-9A-Za-z.-]+)?(?:\\+[0-9A-Za-z.-]+)?");
    private static final Pattern ICON = Pattern.compile("[a-z][a-z0-9-]{0,63}");

    public ConnectorDescriptor {
        requireId(id, "connector id");
        Objects.requireNonNull(version, "version");
        if (!SEMVER.matcher(version).matches()) throw new IllegalArgumentException("Connector versions use semantic versioning");
        Objects.requireNonNull(apiVersion, "apiVersion");
        if (!apiVersion.matches("\\d+\\.\\d+")) throw new IllegalArgumentException("API versions are MAJOR.MINOR");
        Objects.requireNonNull(displayName, "displayName");
        if (icon != null && !ICON.matcher(icon).matches()) throw new IllegalArgumentException("Icons are lucide names");
        presets = List.copyOf(presets);
        if (presets.isEmpty()) throw new IllegalArgumentException("A connector needs at least one preset");
        Objects.requireNonNull(capabilities, "capabilities");
        options = options == null ? ConfigSchema.EMPTY : options;
        credentialKinds = credentialKinds == null ? List.of() : List.copyOf(credentialKinds);
        identityModes = identityModes == null ? List.of() : List.copyOf(identityModes);
        unique(presets.stream().map(Preset::id).toList(), "preset");
        unique(credentialKinds.stream().map(CredentialKind::id).toList(), "credential kind");
        unique(identityModes, "identity mode");
        identityModes.forEach(mode -> requireId(mode, "identity mode"));
        if (credentialKinds.isEmpty() && identityModes.isEmpty()) {
            throw new IllegalArgumentException("A connector needs a credential kind or an identity mode");
        }
        if (options.hasSecrets()) {
            throw new IllegalArgumentException("Options are stored in clear text; declare secrets as credential fields");
        }
        for (Preset preset : presets) {
            var problems = options.validate(preset.defaults());
            if (!problems.isEmpty()) {
                throw new IllegalArgumentException("Preset " + preset.id() + " has invalid defaults: " + problems);
            }
        }
    }

    public Preset preset(String presetId) {
        if (presetId == null) return presets.getFirst();
        return presets.stream().filter(preset -> preset.id().equals(presetId)).findFirst().orElse(null);
    }

    public CredentialKind credentialKind(String kindId) {
        return credentialKinds.stream().filter(kind -> kind.id().equals(kindId)).findFirst().orElse(null);
    }

    /**
     * Checks a connection before it is opened: the preset exists, options match the schema once preset defaults
     * are applied, and the credentials are a kind or identity this connector declared.
     */
    public List<String> validate(ConnectionConfig config, CredentialMaterial credentials) {
        var problems = new ArrayList<String>();
        Preset preset = preset(config.preset());
        if (preset == null) {
            problems.add("Unknown preset '" + config.preset() + "'");
            return problems;
        }
        var merged = new LinkedHashMap<String, Object>(preset.defaults());
        merged.putAll(config.options());
        problems.addAll(options.validate(merged));
        if (credentials != null) {
            switch (credentials) {
                case CredentialMaterial.None none -> {
                    if (!identityModes.contains("host")) problems.add("This connector requires credentials");
                }
                case CredentialMaterial.Identity identity -> {
                    if (!identityModes.contains(identity.mode())) {
                        problems.add("Identity mode '" + identity.mode() + "' is not supported");
                    }
                }
                case CredentialMaterial.Secrets secrets -> {
                    if (credentialKind(secrets.kind()) == null) {
                        problems.add("Credential kind '" + secrets.kind() + "' is not supported");
                    }
                }
            }
        }
        return problems;
    }

    /** This descriptor as JSON, with option and credential schemas as JSON Schema objects. */
    public String toJson() {
        var tree = new LinkedHashMap<String, Object>();
        tree.put("id", id);
        tree.put("version", version);
        tree.put("apiVersion", apiVersion);
        tree.put("displayName", displayName);
        tree.put("icon", icon);
        tree.put("presets", presets.stream().map(preset -> {
            var item = new LinkedHashMap<String, Object>();
            item.put("id", preset.id());
            item.put("displayName", preset.displayName());
            item.put("icon", preset.icon());
            item.put("defaults", preset.defaults());
            return item;
        }).toList());
        var caps = new LinkedHashMap<String, Object>();
        caps.put("kind", capabilities.kind());
        caps.put("archiveSource", capabilities.archiveSource());
        caps.put("archiveTarget", capabilities.archiveTarget());
        caps.put("stub", capabilities.stub());
        caps.put("coldTiers", capabilities.coldTiers());
        caps.put("capacity", capabilities.capacity());
        caps.put("resumableWrites", capabilities.resumableWrites());
        tree.put("capabilities", caps);
        tree.put("options", options.toJsonSchemaTree());
        tree.put("credentialKinds", credentialKinds.stream().map(kind -> {
            var item = new LinkedHashMap<String, Object>();
            item.put("id", kind.id());
            item.put("displayName", kind.displayName());
            item.put("fields", kind.fields().toJsonSchemaTree());
            return item;
        }).toList());
        tree.put("identityModes", identityModes);
        return Json.write(tree);
    }

    private static void unique(List<String> values, String what) {
        var seen = new HashSet<String>();
        for (String value : values) {
            if (!seen.add(value)) throw new IllegalArgumentException("Duplicate " + what + " '" + value + "'");
        }
    }
}
