package uk.appsthatmatter.storage.connector.sftp;

import org.apache.sshd.common.util.security.SecurityProviderChoice;
import org.apache.sshd.common.util.security.SecurityUtils;
import org.apache.sshd.common.util.security.bouncycastle.BouncyCastleSecurityProviderRegistrar;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.Provider;

/**
 * Keeps MINA SSHD inside the connector's class loader. By default it looks classes up through the thread's context
 * class loader, which belongs to the host and may hold another copy of the library, and it adds Bouncy Castle to the
 * JVM's security providers, which would affect the whole host and outlive the connector.
 */
final class SshRuntime {
    private static boolean ready;

    private SshRuntime() {}

    @FunctionalInterface
    interface Action<T> {
        T run() throws IOException, GeneralSecurityException;
    }

    /** Runs {@code action} with the connector's own class loader as the context class loader. */
    static <T> T call(Action<T> action) throws IOException, GeneralSecurityException {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(SshRuntime.class.getClassLoader());
        try {
            prepare();
            return action.run();
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    private static synchronized void prepare() throws GeneralSecurityException {
        if (ready) return;
        // An application with this connector on its class path may have set the library up already.
        if (!SecurityUtils.isRegistrationCompleted() && !SecurityUtils.isProviderRegistered(SecurityUtils.BOUNCY_CASTLE)) {
            var provider = new BouncyCastleProvider();
            SecurityUtils.registerSecurityProvider(new PrivateBouncyCastle(provider));
            SecurityUtils.setDefaultProviderChoice(SecurityProviderChoice.toSecurityProviderChoice(provider));
        }
        SecurityUtils.getKeyFactory("RSA");
        SecurityUtils.isEDDSACurveSupported();
        ready = true;
    }

    /** Uses one provider instance directly instead of registering it with the JVM. */
    private static final class PrivateBouncyCastle extends BouncyCastleSecurityProviderRegistrar {
        private final Provider provider;

        private PrivateBouncyCastle(Provider provider) { this.provider = provider; }

        @Override
        public boolean isNamedProviderUsed() { return false; }

        @Override
        public Provider getSecurityProvider() { return provider; }
    }
}
