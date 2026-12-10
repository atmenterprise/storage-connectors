package uk.appsthatmatter.storage.connector.bundle.loader;

import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.bundle.BundleException;
import uk.appsthatmatter.storage.connector.bundle.BundleManifest;
import uk.appsthatmatter.storage.connector.bundle.VerifiedBundle;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Path;
import java.util.ServiceLoader;

/**
 * A verified bundle loaded into its own {@link ConnectorClassLoader}. Closing it releases the class loader; the
 * host must close every {@code Connector} it opened first.
 */
public final class LoadedConnector implements AutoCloseable {
    private final BundleManifest manifest;
    private final ConnectorClassLoader loader;
    private final ConnectorProvider provider;

    private LoadedConnector(BundleManifest manifest, ConnectorClassLoader loader, ConnectorProvider provider) {
        this.manifest = manifest;
        this.loader = loader;
        this.provider = provider;
    }

    /** Loads the provider named in the manifest from the extracted libraries of {@code bundle}. */
    public static LoadedConnector load(VerifiedBundle bundle) throws BundleException {
        if (bundle.directory() == null) throw new BundleException("Extract the bundle before loading it");
        BundleManifest manifest = bundle.manifest();
        URL[] urls = new URL[bundle.libraries().size()];
        for (int i = 0; i < urls.length; i++) urls[i] = url(bundle.libraries().get(i));
        var loader = new ConnectorClassLoader(manifest.id() + "@" + manifest.version(), urls,
                ConnectorProvider.class.getClassLoader());
        try {
            // A bundle can contain other connectors' jars (smb contains local), so pick the declared provider.
            ConnectorProvider provider = ServiceLoader.load(ConnectorProvider.class, loader).stream()
                    .filter(candidate -> candidate.type().getName().equals(manifest.provider()))
                    .findFirst()
                    .orElseThrow(() -> new BundleException("The bundle does not register " + manifest.provider()))
                    .get();
            var descriptor = provider.descriptor();
            if (!descriptor.id().equals(manifest.id()) || !descriptor.version().equals(manifest.version())
                    || !descriptor.apiVersion().equals(manifest.apiVersion())) {
                throw new BundleException("The provider's descriptor does not match connector.json");
            }
            return new LoadedConnector(manifest, loader, provider);
        } catch (BundleException failure) {
            closeQuietly(loader, failure);
            throw failure;
        } catch (RuntimeException | LinkageError failure) {
            var wrapped = new BundleException("The connector could not be loaded: " + failure, failure);
            closeQuietly(loader, wrapped);
            throw wrapped;
        }
    }

    public BundleManifest manifest() { return manifest; }

    public ConnectorProvider provider() { return provider; }

    public ClassLoader classLoader() { return loader; }

    @Override
    public void close() throws IOException {
        loader.close();
    }

    private static URL url(Path path) throws BundleException {
        try {
            return path.toUri().toURL();
        } catch (MalformedURLException failure) {
            throw new BundleException("Invalid library path", failure);
        }
    }

    private static void closeQuietly(ConnectorClassLoader loader, Exception failure) {
        try {
            loader.close();
        } catch (IOException cleanup) {
            failure.addSuppressed(cleanup);
        }
    }
}
