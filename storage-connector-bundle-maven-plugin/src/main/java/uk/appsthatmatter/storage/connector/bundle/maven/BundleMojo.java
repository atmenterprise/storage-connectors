package uk.appsthatmatter.storage.connector.bundle.maven;

import org.apache.maven.artifact.Artifact;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.Component;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;
import org.apache.maven.project.MavenProjectHelper;
import uk.appsthatmatter.storage.connector.api.ConnectorApi;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.bundle.BundleWriter;
import uk.appsthatmatter.storage.connector.bundle.loader.ConnectorClassLoader;
import uk.appsthatmatter.storage.connector.bundle.signing.Ed25519Keys;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;

/**
 * Packages the module's jar and its runtime dependencies as a connector bundle, attached with classifier
 * {@code connector} unless {@code attach} is off. The descriptor is read from the module's own {@code ConnectorProvider}, so the bundle always
 * matches the code. {@code storage-connector-api} is left out: hosts provide it.
 */
@Mojo(name = "bundle", defaultPhase = LifecyclePhase.PACKAGE, requiresDependencyResolution = ResolutionScope.RUNTIME,
        threadSafe = true)
public class BundleMojo extends AbstractMojo {
    private static final String API_GROUP = "uk.appsthatmatter";
    private static final String API_ARTIFACT = "storage-connector-api";

    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;

    @Component
    private MavenProjectHelper projectHelper;

    /** The provider class. Optional when the module registers exactly one provider of its own. */
    @Parameter(property = "connector.provider")
    private String providerClass;

    /**
     * Ed25519 PKCS#8 private key: a PEM file path or the PEM text itself. Empty builds an unsigned bundle, which
     * hosts accept only with unsigned bundles allowed.
     */
    @Parameter(property = "connector.signing.key")
    private String signingKey;

    @Parameter(defaultValue = "${project.build.directory}", readonly = true)
    private File outputDirectory;

    @Parameter(property = "connector.bundle.skip", defaultValue = "false")
    private boolean skip;

    /**
     * Whether to attach the bundle to the project, so that {@code install} and {@code deploy} upload it with the jar.
     * The release turns it off: bundles are published as GitHub release assets, not to Maven Central.
     */
    @Parameter(property = "connector.bundle.attach", defaultValue = "true")
    private boolean attach;

    @Override
    public void execute() throws MojoExecutionException {
        if (skip) {
            getLog().info("Skipping connector bundle");
            return;
        }
        File jar = project.getArtifact().getFile();
        if (jar == null || !jar.isFile()) throw new MojoExecutionException("Package the module's jar before bundling it");

        List<Path> libraries = new ArrayList<>();
        libraries.add(jar.toPath());
        for (Artifact artifact : project.getArtifacts()) {
            if (!artifact.getArtifactHandler().isAddedToClasspath() || !"jar".equals(artifact.getType())) continue;
            if (API_GROUP.equals(artifact.getGroupId()) && API_ARTIFACT.equals(artifact.getArtifactId())) continue;
            libraries.add(artifact.getFile().toPath());
        }

        try {
            URL[] urls = new URL[libraries.size()];
            for (int i = 0; i < urls.length; i++) urls[i] = libraries.get(i).toUri().toURL();
            URL ownJar = urls[0];
            try (var loader = new ConnectorClassLoader(project.getArtifactId(), urls, ConnectorProvider.class.getClassLoader())) {
                var candidates = ServiceLoader.load(ConnectorProvider.class, loader).stream()
                        .filter(provider -> providerClass == null
                                ? ownJar.equals(provider.type().getProtectionDomain().getCodeSource().getLocation())
                                : provider.type().getName().equals(providerClass))
                        .toList();
                if (candidates.size() != 1) {
                    throw new MojoExecutionException("Expected one ConnectorProvider registered by " + project.getArtifactId()
                            + " but found " + candidates.size() + "; set <providerClass>");
                }
                var provider = candidates.getFirst().get();
                var descriptor = provider.descriptor();
                if (!ConnectorApi.supports(descriptor.apiVersion())) {
                    throw new MojoExecutionException("Connector " + descriptor.id() + " was built against API "
                            + descriptor.apiVersion() + ", which API " + ConnectorApi.VERSION + " does not support");
                }
                Path bundle = outputDirectory.toPath().resolve(descriptor.id() + "-" + descriptor.version() + ".connector.zip");
                PrivateKey key = signingKey();
                BundleWriter.write(bundle, provider.getClass().getName(), descriptor, libraries, key);
                if (key == null) {
                    getLog().warn("Built an UNSIGNED connector bundle; hosts load it only when unsigned bundles are allowed");
                }
                getLog().info("Connector bundle " + descriptor.id() + "@" + descriptor.version() + " with "
                        + libraries.size() + " libraries: " + bundle);
                if (attach) projectHelper.attachArtifact(project, "zip", "connector", bundle.toFile());
            }
        } catch (IOException failure) {
            throw new MojoExecutionException("Could not build the connector bundle: " + failure.getMessage(), failure);
        }
    }

    private PrivateKey signingKey() throws IOException {
        if (signingKey == null || signingKey.isBlank()) return null;
        String text = signingKey.strip().startsWith("-----BEGIN") ? signingKey : Files.readString(Path.of(signingKey.strip()));
        return Ed25519Keys.privateKey(text);
    }
}
