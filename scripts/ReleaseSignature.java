import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.HexFormat;

/** Detached signatures for the release checksum file. Run with the Java 17 source launcher. */
class ReleaseSignature {
    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing " + name);
        }
        return value;
    }

    private static void checkIdentity(X509Certificate certificate) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded());
        if (!HexFormat.of().formatHex(digest).equalsIgnoreCase(required("PLUGIN_SIGNING_CERT_SHA256"))) {
            throw new SecurityException("Signing certificate differs from the configured SHA-256 fingerprint");
        }
    }

    public static void main(String[] args) throws Exception {
        Path directory = Path.of(args[1]);
        Path certFile = directory.resolve("signing-cert.der");
        Path signatureFile = directory.resolve("SHA256SUMS.sig");
        byte[] checksums = Files.readAllBytes(directory.resolve("SHA256SUMS"));
        Signature signature = Signature.getInstance("SHA256withRSA");
        if ("sign".equals(args[0])) {
            KeyStore store = KeyStore.getInstance("PKCS12");
            char[] password = required("PLUGIN_KEYSTORE_PASSWORD").toCharArray();
            byte[] keystore = Base64.getMimeDecoder().decode(required("PLUGIN_KEYSTORE_B64"));
            store.load(new ByteArrayInputStream(keystore), password);
            String alias = required("PLUGIN_KEY_ALIAS");
            X509Certificate certificate = (X509Certificate) store.getCertificate(alias);
            if (certificate == null) throw new IllegalArgumentException("Unknown signing alias");
            checkIdentity(certificate);
            signature.initSign((PrivateKey) store.getKey(alias, password));
            signature.update(checksums);
            Files.write(certFile, certificate.getEncoded());
            Files.write(signatureFile, signature.sign());
        } else if ("verify".equals(args[0])) {
            X509Certificate certificate;
            try (var stream = Files.newInputStream(certFile)) {
                certificate = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(stream);
            }
            checkIdentity(certificate);
            signature.initVerify(certificate);
            signature.update(checksums);
            if (!signature.verify(Files.readAllBytes(signatureFile))) {
                throw new SecurityException("Invalid release signature");
            }
        } else {
            throw new IllegalArgumentException("Expected sign or verify");
        }
    }
}
