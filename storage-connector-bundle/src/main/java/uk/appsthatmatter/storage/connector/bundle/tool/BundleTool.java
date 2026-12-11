package uk.appsthatmatter.storage.connector.bundle.tool;

import uk.appsthatmatter.storage.connector.bundle.BundleVerifier;
import uk.appsthatmatter.storage.connector.bundle.catalog.Catalog;
import uk.appsthatmatter.storage.connector.bundle.signing.Ed25519Keys;
import uk.appsthatmatter.storage.connector.bundle.signing.TrustedKeys;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;

/**
 * Command-line tooling for releases.
 *
 * <pre>
 * keygen  &lt;private-key.pem&gt; &lt;public-key.pem&gt;
 * verify  [--trusted-keys FILE] [--allow-unsigned] &lt;bundle.zip&gt;...
 * catalog --out DIR [--base-url URL | --url-template TEMPLATE] [--merge CATALOG] [--signing-key FILE]
 *         [--trusted-keys FILE] [--allow-unsigned] &lt;bundle.zip&gt;...
 * </pre>
 * {@code --url-template} sets each bundle's URL, with {@code {id}}, {@code {version}} and {@code {file}} placeholders.
 * {@code --merge} adds the bundles to a published catalog, whose signature ({@code CATALOG.sig}) is verified first.
 * <pre>
 * </pre>
 */
public final class BundleTool {
    private BundleTool() {}

    public static void main(String[] args) {
        try {
            System.exit(run(args, System.out));
        } catch (IOException | IllegalArgumentException failure) {
            System.err.println("error: " + failure.getMessage());
            System.exit(1);
        }
    }

    static int run(String[] args, PrintStream out) throws IOException {
        if (args.length == 0) return usage(out);
        var options = new Options(List.of(args).subList(1, args.length));
        switch (args[0]) {
            case "keygen" -> {
                if (options.files.size() != 2) return usage(out);
                var pair = Ed25519Keys.generate();
                Path privateFile = Path.of(options.files.get(0));
                Files.writeString(privateFile, Ed25519Keys.pem(pair.getPrivate()));
                try {
                    Files.setPosixFilePermissions(privateFile, PosixFilePermissions.fromString("rw-------"));
                } catch (UnsupportedOperationException ignored) {
                    // Not a POSIX filesystem.
                }
                Files.writeString(Path.of(options.files.get(1)), Ed25519Keys.pem(pair.getPublic()));
                out.println("key id " + Ed25519Keys.keyId(pair.getPublic()));
            }
            case "verify" -> {
                var verifier = options.verifier();
                for (String file : options.files) {
                    var bundle = verifier.verify(Files.readAllBytes(Path.of(file)));
                    out.printf("%s %s@%s api=%s sha256=%s signer=%s%n", file, bundle.manifest().id(),
                            bundle.manifest().version(), bundle.manifest().apiVersion(), bundle.sha256(),
                            bundle.signed() ? bundle.signerKeyId() : "unsigned");
                }
            }
            case "catalog" -> {
                if (options.out == null || options.files.isEmpty()) return usage(out);
                if (options.baseUrl != null && options.urlTemplate != null) {
                    throw new IllegalArgumentException("use either --base-url or --url-template");
                }
                var bundles = options.files.stream().map(Path::of).toList();
                var catalog = options.urlTemplate != null
                        ? Catalog.fromBundles(bundles, (bundle, file) -> Catalog.expand(options.urlTemplate, bundle, file), options.verifier())
                        : Catalog.fromBundles(bundles, options.baseUrl, options.verifier());
                if (options.merge != null) {
                    Path previous = Path.of(options.merge);
                    Path signature = previous.resolveSibling(previous.getFileName() + ".sig");
                    var published = Catalog.parse(Files.readAllBytes(previous),
                            Files.exists(signature) ? Files.readAllBytes(signature) : null,
                            options.trustedKeys(), options.allowUnsigned);
                    catalog = published.merge(catalog);
                }
                var key = options.signingKey == null ? null
                        : Ed25519Keys.privateKey(Files.readString(Path.of(options.signingKey)));
                catalog.write(Path.of(options.out), key);
                out.println("wrote " + catalog.connectors().size() + " connectors to " + options.out
                        + (key == null ? " (unsigned)" : ""));
            }
            default -> {
                return usage(out);
            }
        }
        return 0;
    }

    private static int usage(PrintStream out) {
        out.println("""
                usage:
                  keygen  <private-key.pem> <public-key.pem>
                  verify  [--trusted-keys FILE] [--allow-unsigned] <bundle.zip>...
                  catalog --out DIR [--base-url URL | --url-template TEMPLATE] [--merge CATALOG] [--signing-key FILE]
                          [--trusted-keys FILE] [--allow-unsigned] <bundle.zip>...""");
        return 2;
    }

    private static final class Options {
        final List<String> files = new ArrayList<>();
        String trustedKeys;
        String signingKey;
        String baseUrl;
        String urlTemplate;
        String merge;
        String out;
        boolean allowUnsigned;

        Options(List<String> args) {
            for (int i = 0; i < args.size(); i++) {
                String arg = args.get(i);
                switch (arg) {
                    case "--trusted-keys" -> trustedKeys = value(args, ++i, arg);
                    case "--signing-key" -> signingKey = value(args, ++i, arg);
                    case "--base-url" -> baseUrl = value(args, ++i, arg);
                    case "--url-template" -> urlTemplate = value(args, ++i, arg);
                    case "--merge" -> merge = value(args, ++i, arg);
                    case "--out" -> out = value(args, ++i, arg);
                    case "--allow-unsigned" -> allowUnsigned = true;
                    default -> {
                        if (arg.startsWith("--")) throw new IllegalArgumentException("unknown option " + arg);
                        files.add(arg);
                    }
                }
            }
        }

        BundleVerifier verifier() throws IOException {
            return new BundleVerifier(trustedKeys(), allowUnsigned);
        }

        TrustedKeys trustedKeys() throws IOException {
            return trustedKeys == null ? TrustedKeys.NONE : TrustedKeys.parse(Files.readString(Path.of(trustedKeys)));
        }

        private static String value(List<String> args, int index, String option) {
            if (index >= args.size()) throw new IllegalArgumentException(option + " needs a value");
            return args.get(index);
        }
    }
}
