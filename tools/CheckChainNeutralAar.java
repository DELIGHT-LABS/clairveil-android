import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/** Check shipped bytes, including constant pools; moving a chain codec to a different package is not sufficient. */
final class CheckChainNeutralAar {
    private static final List<String> FORBIDDEN = List.of(
        "@maroo-chain/", "maroo-", "maroo/", "maroo.io", "Maroo", "io/delightlabs/core/privacy", "IPrivacyV2Abi", "atokrw", "aokrw",
        "100000000000000000000000000000000000000b",
        "PrivacyDeposit(address,address,string,bytes)", "PrivacyTransfer(address,address,bytes)",
        "PrivacyWithdraw(address,address,address,string)", "PrivacySingleProofBatchTransfer(address,address,bytes32,bytes,uint8,uint8)"
    );

    private static void check(String path, byte[] data) {
        if (path.toLowerCase(Locale.ROOT).contains("maroo")) throw new IllegalStateException("Chain-specific path: " + path);
        String text = new String(data, StandardCharsets.ISO_8859_1);
        for (String needle : FORBIDDEN) {
            if (text.contains(needle)) {
                throw new IllegalStateException("Chain-specific marker '" + needle + "' in " + path);
            }
        }
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 1) throw new IllegalArgumentException("Usage: CheckChainNeutralAar.java file.aar");
        try (var aar = new ZipFile(Path.of(args[0]).toFile())) {
            if (aar.getEntry("classes.jar") == null) throw new IllegalArgumentException("AAR has no classes.jar");
            var entries = aar.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                try (var input = aar.getInputStream(entry)) {
                    String name = entry.getName();
                    if (name.endsWith(".jar")) {
                        check(name, new byte[0]);
                        try (var jar = new ZipInputStream(input)) {
                            for (var file = jar.getNextEntry(); file != null; file = jar.getNextEntry()) {
                                if (!file.isDirectory()) check(name + "!/" + file.getName(), jar.readAllBytes());
                            }
                        }
                    } else {
                        check(name, input.readAllBytes());
                    }
                }
            }
        }
    }
}
