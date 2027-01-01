import com.android.apksig.ApkSigner;
import java.io.File;
import java.io.FileInputStream;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Collections;

public class Sign {
  public static void main(String[] args) throws Exception {
    String in = args[0], out = args[1], ks = args[2], alias = args[3], pass = args[4];
    KeyStore keyStore = KeyStore.getInstance("PKCS12");
    try (FileInputStream fis = new FileInputStream(ks)) {
      keyStore.load(fis, pass.toCharArray());
    }
    PrivateKey key = (PrivateKey) keyStore.getKey(alias, pass.toCharArray());
    Certificate[] chain = keyStore.getCertificateChain(alias);
    X509Certificate[] certs = new X509Certificate[chain.length];
    for (int i = 0; i < chain.length; i++) certs[i] = (X509Certificate) chain[i];
    ApkSigner.SignerConfig cfg = new ApkSigner.SignerConfig.Builder(
        "voicekey", key, Arrays.asList(certs)).build();
    ApkSigner signer = new ApkSigner.Builder(Collections.singletonList(cfg))
        .setInputApk(new File(in))
        .setOutputApk(new File(out))
        .setV1SigningEnabled(false)
        .setV2SigningEnabled(true)
        .setV3SigningEnabled(false)
        .build();
    signer.sign();
    System.out.println("signed " + out);
  }
}
