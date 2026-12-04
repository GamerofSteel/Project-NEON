package Datenbanken;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;

/**
 * Verschlüsselt Passwörter (RCON, LuckPerms) bevor sie in der Datenbank landen.
 *
 *  - Verfahren: AES-256-GCM (verschlüsselt und erkennt Manipulationen).
 *  - Der Schlüssel kommt aus der Umgebungsvariable BOT_SECRET_KEY – er steht NIE in der Datenbank.
 *    Wer nur die .db-Datei hat, kann die Passwörter nicht lesen.
 *  - Jeder Wert ist zusätzlich an Server-ID und Einstellung gebunden: ein verschlüsselter Wert lässt sich
 *    nicht einfach in einen anderen Server oder eine andere Einstellung kopieren.
 *  - Gespeichert wird "enc:v1:" + Base64(IV + verschlüsselte Daten).
 *
 * Schlüssel erzeugen (einmalig, z. B. auf dem VPS):   openssl rand -base64 32
 * WICHTIG: Den Schlüssel sicher aufbewahren! Geht er verloren, müssen alle Passwörter neu eingegeben werden.
 *
 * Ohne BOT_SECRET_KEY werden Passwörter unverschlüsselt gespeichert (mit Warnung in der Konsole) –
 * praktisch zum Testen am eigenen PC, auf dem VPS aber immer den Schlüssel setzen.
 */
public final class SecretCrypto {

    private SecretCrypto() {}

    private static final String PREFIX = "enc:v1:";
    private static final int IV_LENGTH = 12;     // Standard für GCM
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final SecretKeySpec KEY = loadKey();
    private static volatile boolean warned = false;

    /** Ist ein Schlüssel gesetzt (BOT_SECRET_KEY)? */
    public static boolean isAvailable() {
        return KEY != null;
    }

    /** Ist der gespeicherte Wert verschlüsselt? */
    public static boolean isEncrypted(String stored) {
        return stored != null && stored.startsWith(PREFIX);
    }

    /** Verschlüsselt ein Passwort. Ohne Schlüssel wird der Klartext zurückgegeben (mit Warnung). */
    public static String encrypt(String guildId, String setting, String plain) {
        if (plain == null) return null;
        if (KEY == null) {
            warnOnce();
            return plain;
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            RANDOM.nextBytes(iv);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, KEY, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad(guildId, setting));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));

            byte[] combined = ByteBuffer.allocate(iv.length + encrypted.length).put(iv).put(encrypted).array();
            return PREFIX + Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("Passwort konnte nicht verschlüsselt werden: " + e.getMessage(), e);
        }
    }

    /**
     * Entschlüsselt einen gespeicherten Wert. Unverschlüsselte (alte) Werte werden unverändert zurückgegeben.
     * Gibt null zurück, wenn der Wert nicht entschlüsselt werden kann (falscher oder fehlender Schlüssel).
     */
    public static String decrypt(String guildId, String setting, String stored) {
        if (stored == null || !isEncrypted(stored)) return stored;
        if (KEY == null) {
            System.err.println("[Crypto] " + setting + " ist verschlüsselt, aber BOT_SECRET_KEY ist nicht gesetzt.");
            return null;
        }
        try {
            byte[] combined = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            ByteBuffer buffer = ByteBuffer.wrap(combined);
            byte[] iv = new byte[IV_LENGTH];
            buffer.get(iv);
            byte[] encrypted = new byte[buffer.remaining()];
            buffer.get(encrypted);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, KEY, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad(guildId, setting));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (Exception e) {
            System.err.println("[Crypto] " + setting + " konnte nicht entschlüsselt werden "
                    + "(falscher BOT_SECRET_KEY?): " + e.getMessage());
            return null;
        }
    }

    // ------------------------------------------------------------------

    // Bindet den Wert an Server und Einstellung
    private static byte[] aad(String guildId, String setting) {
        return (guildId + ":" + setting).getBytes(StandardCharsets.UTF_8);
    }

    // AES-256-Schlüssel aus BOT_SECRET_KEY (beliebiger Text, am besten 32 zufällige Bytes in Base64)
    private static SecretKeySpec loadKey() {
        // System-Property zuerst (setzt z. B. der Lasttest mit einem zufälligen Testschlüssel), sonst Umgebungsvariable
        String secret = System.getProperty("bot.secretKey");
        if (secret == null || secret.isBlank()) secret = env("BOT_SECRET_KEY");
        if (secret == null) return null;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(hash, "AES");
        } catch (Exception e) {
            throw new IllegalStateException("Schlüssel konnte nicht erstellt werden", e);
        }
    }

    private static void warnOnce() {
        if (warned) return;
        warned = true;
        System.err.println("[Crypto] ⚠️ BOT_SECRET_KEY ist nicht gesetzt – Passwörter werden UNVERSCHLÜSSELT gespeichert!");
    }

    /** Liest eine Umgebungsvariable tolerant (Leerzeichen und Groß-/Kleinschreibung im Namen egal). */
    private static String env(String name) {
        for (Map.Entry<String, String> entry : System.getenv().entrySet()) {
            if (entry.getKey().trim().equalsIgnoreCase(name)) {
                String value = entry.getValue().trim();
                return value.isEmpty() ? null : value;
            }
        }
        return null;
    }
}