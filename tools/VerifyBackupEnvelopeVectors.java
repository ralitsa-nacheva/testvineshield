import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;

/** Independent JDK17+ reference verifier. Uses only public synthetic vectors. */
public class VerifyBackupEnvelopeVectors {
    public static void main(String[] args) throws Exception {
        var props = new Properties();
        try (var in = Files.newInputStream(Path.of(args.length == 0 ? "tools/fixtures/backup_envelope_v1.properties" : args[0]))) {
            props.load(in);
        }
        var hex = HexFormat.of();
        int count = Integer.parseInt(props.getProperty("count"));
        for (int i = 0; i < count; i++) {
            char[] password = new String(hex.parseHex(props.getProperty(i+".password_utf8")), StandardCharsets.UTF_8).toCharArray();
            byte[] plain = hex.parseHex(props.getProperty(i+".plaintext"));
            byte[] salt = hex.parseHex(props.getProperty(i+".salt"));
            byte[] iv = hex.parseHex(props.getProperty(i+".iv"));
            byte[] expected = hex.parseHex(props.getProperty(i+".envelope"));
            var spec = new PBEKeySpec(password, salt, 600000, 512);
            byte[] key;
            try { key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(); }
            finally { spec.clearPassword(); Arrays.fill(password, '\0'); }
            try {
                var cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
                var encKey = new SecretKeySpec(key, 32, 32, "AES");
                cipher.init(Cipher.ENCRYPT_MODE, encKey, new IvParameterSpec(iv));
                byte[] ciphertext = cipher.doFinal(plain);
                byte[] header = ByteBuffer.allocate(49).put("VSHLDBK1".getBytes(StandardCharsets.US_ASCII))
                    .put((byte)1).putInt(600000).put(salt).putInt(ciphertext.length).array();
                var mac = Mac.getInstance("HmacSHA512");
                mac.init(new SecretKeySpec(key, 0, 32, "HmacSHA512"));
                mac.update(header); mac.update(iv); mac.update(ciphertext);
                byte[] tag = Arrays.copyOf(mac.doFinal(ByteBuffer.allocate(8).putLong(49L*8).array()), 32);
                byte[] actual = ByteBuffer.allocate(65+ciphertext.length+32).put(header).put(iv).put(ciphertext).put(tag).array();
                if (!MessageDigest.isEqual(actual, expected)) throw new AssertionError("Envelope vector " + i);
                cipher.init(Cipher.DECRYPT_MODE, encKey, new IvParameterSpec(iv));
                if (!MessageDigest.isEqual(cipher.doFinal(ciphertext), plain)) throw new AssertionError("Plaintext vector " + i);
            } finally { Arrays.fill(key, (byte)0); }
        }
        System.out.println("Passed: " + count + " independent JDK PBKDF2/AES-CBC/HMAC envelope vectors. Android/iOS/Kotlin execution not implied.");
    }
}
