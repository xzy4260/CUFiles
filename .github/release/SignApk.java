import com.android.apksig.DefaultApkSignerEngine;
import com.android.apksig.apk.ApkUtils;
import com.android.apksig.util.DataSources;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/** Sign the original aligned ZIP sections in place without rebuilding any APK entries. */
class SignApk {
    private static DefaultApkSignerEngine.SignerConfig signerConfig() throws Exception {
        char[] password = System.getenv("KEYSTORE_PASSWORD").toCharArray();
        byte[] encoded = Base64.getDecoder().decode(System.getenv("KEYSTORE_BASE64"));
        try {
            KeyStore store = KeyStore.getInstance("PKCS12");
            store.load(new ByteArrayInputStream(encoded), password);
            return new DefaultApkSignerEngine.SignerConfig.Builder("release",
                (PrivateKey) store.getKey("release", password),
                List.of((X509Certificate) store.getCertificate("release"))).build();
        } finally {
            Arrays.fill(password, '\0');
            Arrays.fill(encoded, (byte) 0);
        }
    }

    public static void main(String[] args) throws Exception {
        byte[] bytes = Files.readAllBytes(Path.of(args[0]));
        var apk = DataSources.asDataSource(ByteBuffer.wrap(bytes));
        var zip = ApkUtils.findZipSections(apk);
        int start = Math.toIntExact(zip.getZipCentralDirectoryOffset());
        int end = Math.toIntExact(zip.getZipEndOfCentralDirectoryOffset());
        if (start + zip.getZipCentralDirectorySizeBytes() != end) throw new IllegalArgumentException("Invalid directory");
        var manifest = ApkUtils.getAndroidManifest(apk);
        int minSdk = ApkUtils.getMinSdkVersionFromBinaryAndroidManifest(manifest.duplicate());
        if (minSdk < 24 || !"com.cufiles".equals(ApkUtils.getPackageNameFromBinaryAndroidManifest(manifest.duplicate()))
                || ApkUtils.getDebuggableFromBinaryAndroidManifest(manifest.duplicate())) {
            throw new IllegalArgumentException("Expected a CUFiles release APK");
        }
        // The section API leaves the original ZIP entries and page alignment untouched.
        try (var signer = new DefaultApkSignerEngine.Builder(List.of(signerConfig()), minSdk)
                .setV1SigningEnabled(false).setV2SigningEnabled(true).setV3SigningEnabled(false).build()) {
            var request = signer.outputZipSections(apk.slice(0, start), apk.slice(start, end - start),
                apk.slice(end, bytes.length - end));
            byte[] block = request.getApkSigningBlock();
            var eocd = ByteBuffer.wrap(bytes, end, bytes.length - end).slice().order(ByteOrder.LITTLE_ENDIAN);
            ApkUtils.setZipEocdCentralDirectoryOffset(eocd, start + block.length);
            try (var out = Files.newOutputStream(Path.of(args[1]), StandardOpenOption.CREATE_NEW)) {
                out.write(bytes, 0, start);
                out.write(block);
                out.write(bytes, start, bytes.length - start);
            }
            request.done();
            signer.outputDone();
        }
    }
}
