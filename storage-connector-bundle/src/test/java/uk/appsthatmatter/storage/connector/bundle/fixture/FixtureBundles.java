package uk.appsthatmatter.storage.connector.bundle.fixture;

import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.bundle.BundleWriter;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Builds bundles around {@link FixtureProvider}, and edits them to simulate tampering. */
public final class FixtureBundles {
    private FixtureBundles() {}

    /** Writes {@code dir/<fileName>}, signed with {@code key} or unsigned when it is {@code null}. */
    public static Path bundle(Path dir, String fileName, PrivateKey key) throws IOException {
        Path bundle = dir.resolve(fileName);
        BundleWriter.write(bundle, FixtureProvider.class.getName(), FixtureProvider.DESCRIPTOR,
                List.of(connectorJar(dir)), key);
        return bundle;
    }

    /** A jar holding the fixture provider and its service registration, as a connector build would produce. */
    private static Path connectorJar(Path dir) throws IOException {
        Path jar = dir.resolve("fixture.jar");
        String resource = FixtureProvider.class.getName().replace('.', '/') + ".class";
        try (var out = new JarOutputStream(Files.newOutputStream(jar));
             InputStream classBytes = FixtureProvider.class.getClassLoader().getResourceAsStream(resource)) {
            out.putNextEntry(new JarEntry(resource));
            classBytes.transferTo(out);
            out.putNextEntry(new JarEntry("META-INF/services/" + ConnectorProvider.class.getName()));
            out.write(FixtureProvider.class.getName().getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return jar;
    }

    public static byte[] read(byte[] zip, String name) throws IOException {
        try (var in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (ZipEntry entry; (entry = in.getNextEntry()) != null; ) {
                if (entry.getName().equals(name)) return in.readAllBytes();
            }
        }
        throw new IllegalArgumentException(name);
    }

    public static byte[] rewrite(byte[] zip, String name, byte[] replacement) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var in = new ZipInputStream(new ByteArrayInputStream(zip)); var copy = new ZipOutputStream(out)) {
            for (ZipEntry entry; (entry = in.getNextEntry()) != null; ) {
                copy.putNextEntry(new ZipEntry(entry.getName()));
                copy.write(entry.getName().equals(name) ? replacement : in.readAllBytes());
                copy.closeEntry();
            }
        }
        return out.toByteArray();
    }

    public static byte[] add(byte[] zip, String name, byte[] content) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var in = new ZipInputStream(new ByteArrayInputStream(zip)); var copy = new ZipOutputStream(out)) {
            for (ZipEntry entry; (entry = in.getNextEntry()) != null; ) {
                copy.putNextEntry(new ZipEntry(entry.getName()));
                copy.write(in.readAllBytes());
                copy.closeEntry();
            }
            copy.putNextEntry(new ZipEntry(name));
            copy.write(content);
            copy.closeEntry();
        }
        return out.toByteArray();
    }
}
