package smartsync.server;

import static smartsync.server.Store.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;

final class Security {
    static final Pattern USER = Pattern.compile("[a-z0-9][a-z0-9_-]{2,47}");
    static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{32,128}");
    private static final char[] BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();
    private final Semaphore hashing = new Semaphore(2);
    private final Store store;
    private final JsonNode legacy;
    private final SecretKeySpec key;
    private final String dummy;

    record Identity(String user, String session, Map<String,String> roles) {
        boolean personal() { return session != null; }
    }
    private record Account(String password) {}

    Security(Store store, JsonNode config, Path keyPath) throws Exception {
        this.store = store;
        legacy = config.path("accounts");
        byte[] secret = Files.readAllBytes(keyPath);
        if (secret.length != 32) throw new IllegalArgumentException("Invalid TOTP encryption key");
        key = new SecretKeySpec(secret, "AES");
        dummy = passwordHash(random(20).getBytes(StandardCharsets.UTF_8));
    }

    static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }
    static String random(int length) { return Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(length)); }
    static String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (Exception failure) { throw new IllegalStateException(failure); }
    }
    static String hash(String text) { return hash(text.getBytes(StandardCharsets.UTF_8)); }
    private static boolean equal(String left, String right) {
        return MessageDigest.isEqual(left.getBytes(StandardCharsets.UTF_8), right.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] argon(byte[] password, byte[] salt, int mem, int iterations, int lanes) {
        var settings = new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13).withMemoryAsKB(mem)
            .withIterations(iterations).withParallelism(lanes).withSalt(salt).build();
        var algorithm = new Argon2BytesGenerator();
        algorithm.init(settings);
        byte[] digest = new byte[32];
        algorithm.generateBytes(password, digest);
        return digest;
    }

    private static String passwordHash(byte[] password) {
        byte[] salt = randomBytes(16);
        var base = Base64.getEncoder().withoutPadding();
        return "$argon2id$v=19$m=65536,t=3,p=1$" + base.encodeToString(salt) + "$"
            + base.encodeToString(argon(password, salt, 65536, 3, 1));
    }

    private static boolean verifies(byte[] password, String saved) {
        String[] parts = saved.split("\\$", -1);
        String[] params = parts[3].split(",");
        byte[] salt = Base64.getDecoder().decode(parts[4]);
        byte[] digest = argon(password, salt, Integer.parseInt(params[0].substring(2)),
            Integer.parseInt(params[1].substring(2)), Integer.parseInt(params[2].substring(2)));
        return MessageDigest.isEqual(digest, Base64.getDecoder().decode(parts[5]));
    }

    String login(String name, String password, String otp, boolean register) throws Exception {
        String username = name.strip().toLowerCase(Locale.ROOT);
        byte[] secret = password.getBytes(StandardCharsets.UTF_8);
        if (!USER.matcher(username).matches() || secret.length < 8 || secret.length > 256)
            throw new Problem(400, "Alege un nume de utilizator valid și o parolă de minimum 8 caractere.");
        if (!hashing.tryAcquire()) throw new Problem(429, "Încearcă din nou peste câteva secunde.");
        try {
            Account account = store.read(db -> one(db, row -> new Account(row.getString(1)),
                "SELECT password FROM account WHERE name=?", username));
            if (register && (account != null || legacy.has(username))) throw new Problem(409, "Acest nume este deja folosit.");
            final String hashed;
            if (register) hashed = passwordHash(secret);
            else {
                if (!verifies(secret, account == null ? dummy : account.password()) || account == null)
                    throw new Problem(401, "Utilizator sau parolă incorectă.");
                hashed = null;
            }
            String token = random(32);
            store.write(db -> {
                if (register && update(db, "INSERT INTO account(name,password) VALUES (?,?) ON CONFLICT DO NOTHING",
                    username, hashed) == 0) throw new Problem(409, "Acest nume este deja folosit.");
                if (!register) {
                    byte[] enabled = one(db, row -> row.getBytes(1),
                        "SELECT otp_secret FROM account WHERE name=? FOR UPDATE", username);
                    if (enabled != null) consumeOtp(db, username, enabled, otp);
                }
                update(db, "DELETE FROM session WHERE expires<=?", Server.now());
                update(db, "INSERT INTO session VALUES (?,?,?)", hash(token), username, Server.now() + 60L * 86400);
                audit(db, null, username, register ? "register" : "login", "");
                return null;
            });
            return username + ":" + token;
        } finally { hashing.release(); }
    }

    Identity authenticate(String authorization) throws Exception {
        if (authorization == null || !authorization.startsWith("Bearer ")) throw expired();
        String[] parts = authorization.substring(7).split(":", -1);
        if (parts.length != 2 || !USER.matcher(parts[0]).matches() || !TOKEN.matcher(parts[1]).matches()) throw expired();
        String name = parts[0];
        String fingerprint = hash(parts[1]);
        JsonNode old = legacy.get(name);
        if (old != null && equal(old.path("token_sha256").asText(), fingerprint)) {
            Map<String,String> roles = new LinkedHashMap<>();
            old.path("projects").properties().forEach(e -> roles.put(e.getKey(), e.getValue().asText()));
            return new Identity(name, null, roles);
        }
        return store.read(db -> {
            if (one(db, r -> true, "SELECT 1 FROM session WHERE token=? AND account=? AND expires>?",
                fingerprint, name, Server.now()) == null) throw expired();
            Map<String,String> roles = new LinkedHashMap<>();
            for (var pair : all(db, r -> Map.entry(r.getString(1),r.getString(2)),
                "SELECT project,role FROM team_member WHERE account=?", name)) roles.put(pair.getKey(),pair.getValue());
            return new Identity(name, fingerprint, roles);
        });
    }
    private static Problem expired() { return new Problem(401, "Sesiunea a expirat. Intră din nou în cont."); }

    private byte[] seal(byte[] secret) throws Exception {
        var nonce = randomBytes(12);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
        byte[] ciphertext = cipher.doFinal(secret);
        return ByteBuffer.allocate(12 + ciphertext.length).put(nonce).put(ciphertext).array();
    }
    private byte[] unseal(byte[] bytes) throws Exception {
        var data = ByteBuffer.wrap(bytes);
        byte[] nonce = new byte[12];
        data.get(nonce);
        byte[] ciphertext = new byte[data.remaining()];
        data.get(ciphertext);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, nonce));
        return cipher.doFinal(ciphertext);
    }

    private static String base32(byte[] bytes) {
        var out = new StringBuilder();
        int hold = 0, bits = 0;
        for (byte value : bytes) {
            hold = (hold << 8) | Byte.toUnsignedInt(value);
            bits += 8;
            while (bits >= 5) { bits -= 5; out.append(BASE32[(hold >> bits) & 31]); }
        }
        if (bits > 0) out.append(BASE32[(hold << (5 - bits)) & 31]);
        return out.toString();
    }
    private static long otpStep(byte[] key, String code) throws Exception {
        if (!code.matches("[0-9]{6}")) return -1;
        var mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(key, "HmacSHA1"));
        long current = Server.now() / 30;
        for (long step = current - 1; step <= current + 1; step++) {
            byte[] digest = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
            int offset = digest[digest.length - 1] & 15;
            int value = (ByteBuffer.wrap(digest).getInt(offset) & 0x7fffffff) % 1_000_000;
            if (equal(code, String.format(Locale.ROOT, "%06d", value))) return step;
        }
        return -1;
    }

    private void consumeOtp(java.sql.Connection db, String user, byte[] stored, String code) throws Exception {
        if (code.isBlank()) throw new Problem(428, "Introdu codul din aplicația de autentificare.");
        long step = otpStep(unseal(stored), code);
        if (step >= 0 && update(db, "UPDATE account SET otp_step=? WHERE name=? AND otp_step<? AND otp_secret=?",
            step, user, step, stored) == 1) return;
        if (step < 0 && update(db, "DELETE FROM otp_recovery WHERE account=? AND token=?", user, hash(code)) == 1) return;
        throw new Problem(401, "Codul de autentificare a fost folosit sau este incorect.");
    }

    String otpStatus(Identity identity) throws Exception {
        return store.read(db -> one(db, row -> row.getBoolean(1),
            "SELECT otp_secret IS NOT NULL FROM account WHERE name=?", identity.user())) == Boolean.TRUE ? "on" : "off";
    }
    String prepareOtp(Identity identity) throws Exception {
        byte[] secret = randomBytes(20);
        return store.write(db -> {
            boolean active = Boolean.TRUE.equals(one(db, row -> row.getBoolean(1),
                "SELECT otp_secret IS NOT NULL FROM account WHERE name=? FOR UPDATE", identity.user()));
            if (active) throw new Problem(409, "Autentificarea în doi pași este deja activă.");
            update(db, "INSERT INTO otp_pending VALUES (?,?,?) ON CONFLICT(account) DO UPDATE SET secret=excluded.secret,expires=excluded.expires",
                identity.user(), seal(secret), Server.now()+600);
            return base32(secret);
        });
    }
    java.util.List<String> activateOtp(Identity identity, String code) throws Exception {
        return store.write(db -> {
            byte[] prompted = one(db, row -> row.getBytes(1),
                "DELETE FROM otp_pending WHERE account=? AND expires>? RETURNING secret", identity.user(),Server.now());
            if (prompted == null || otpStep(unseal(prompted),code) < 0)
                throw new Problem(400, "Codul este incorect sau configurarea a expirat.");
            if (update(db, "UPDATE account SET otp_secret=?,otp_step=-1 WHERE name=? AND otp_secret IS NULL",
                prompted,identity.user()) == 0) throw new Problem(409, "Autentificarea în doi pași este deja activă.");
            update(db, "DELETE FROM session WHERE account=? AND token<>?",identity.user(),identity.session());
            var recover = new ArrayList<String>();
            for (int i = 0; i < 8; i++) {
                String token = random(12);
                recover.add(token);
                update(db,"INSERT INTO otp_recovery VALUES (?,?)",identity.user(),hash(token));
            }
            audit(db,null,identity.user(),"otp_enabled","");
            return recover;
        });
    }
    void disableOtp(Identity identity, String code) throws Exception {
        store.write(db -> {
            byte[] stored = one(db,r -> r.getBytes(1),"SELECT otp_secret FROM account WHERE name=? FOR UPDATE",identity.user());
            if (stored != null) {
                consumeOtp(db,identity.user(),stored,code);
                update(db,"UPDATE account SET otp_secret=NULL,otp_step=-1 WHERE name=?",identity.user());
                update(db,"DELETE FROM otp_recovery WHERE account=?",identity.user());
                audit(db,null,identity.user(),"otp_disabled","");
            }
            return null;
        });
    }
}
