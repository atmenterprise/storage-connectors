package uk.appsthatmatter.storage.connector.bundle.loader;

import uk.appsthatmatter.storage.connector.api.ConnectorProvider;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Objects;

/**
 * A child-first class loader for one connector version. It shares only the JDK and the API packages
 * ({@code uk.appsthatmatter.storage.connector.api} and its subpackages) with the host, so the libraries inside a
 * connector cannot clash with the host's or another connector's.
 */
public final class ConnectorClassLoader extends URLClassLoader {
    /** Prefix of every class in storage-connector-api. */
    static final String API_PREFIX = ConnectorProvider.class.getPackageName() + ".";

    static {
        registerAsParallelCapable();
    }

    private final ClassLoader api;

    public ConnectorClassLoader(String name, URL[] libraries, ClassLoader apiLoader) {
        super(name, libraries, ClassLoader.getPlatformClassLoader());
        this.api = Objects.requireNonNull(apiLoader, "apiLoader");
    }

    static boolean isApiClass(String className) {
        return className.startsWith(API_PREFIX);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (isApiClass(name)) return api.loadClass(name);
        if (name.startsWith("java.")) return super.loadClass(name, resolve);
        synchronized (getClassLoadingLock(name)) {
            Class<?> loaded = findLoadedClass(name);
            if (loaded == null) {
                try {
                    loaded = findClass(name);
                } catch (ClassNotFoundException notInConnector) {
                    loaded = getParent().loadClass(name);
                }
            }
            if (resolve) resolveClass(loaded);
            return loaded;
        }
    }

    @Override
    public URL getResource(String name) {
        URL own = findResource(name);
        return own != null ? own : getParent().getResource(name);
    }

    @Override
    public Enumeration<URL> getResources(String name) throws IOException {
        var resources = Collections.list(findResources(name));
        resources.addAll(Collections.list(getParent().getResources(name)));
        return Collections.enumeration(resources);
    }
}
