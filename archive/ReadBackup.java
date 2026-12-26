import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

class ReadBackup {
    static byte[] decode(byte[] input, char[] password) throws Exception {
        var header = new String(input, 0, 10, StandardCharsets.US_ASCII);
        if (!header.equals("plateit-1\n") && !header.equals("plateit-2\n")) {
            throw new IllegalArgumentException("Unknown backup format");
        }
        var salt = Arrays.copyOfRange(input, 10, 26);
        var spec = new PBEKeySpec(password, salt, 600000, 256);
        Arrays.fill(password, '\0');
        var factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        var key = factory.generateSecret(spec).getEncoded();
        spec.clearPassword();
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, input, 26, 12));
        Arrays.fill(key, (byte) 0);
        cipher.updateAAD(input, 0, 10);
        var body = cipher.doFinal(input, 38, input.length - 38);
        if (header.equals("plateit-1\n")) return body;
        try (var gzip = new GZIPInputStream(new ByteArrayInputStream(body))) {
            int limit = 128 * 1024 * 1024;
            var data = gzip.readNBytes(limit + 1);
            if (data.length > limit) throw new IllegalArgumentException("Diary exceeds size limit");
            return data;
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2 || System.console() == null) {
            throw new IllegalArgumentException("Run in a terminal: java ReadBackup.java backup.plateit diary.json");
        }
        var source = Path.of(args[0]);
        if (Files.size(source) > 32 * 1024 * 1024) throw new IllegalArgumentException("Backup exceeds size limit");
        var data = decode(Files.readAllBytes(source), System.console().readPassword("Passphrase: "));
        Files.write(Path.of(args[1]), data, StandardOpenOption.CREATE_NEW);
    }
}
