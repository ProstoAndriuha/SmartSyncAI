package smartsync.server;

import static smartsync.server.Store.*;
import static smartsync.server.Server.now;

import java.security.SecureRandom;
import java.util.Locale;

final class Deliveries {
    private static final long EXPIRES_AFTER = 7L * 86400;
    private static final long ACCOUNT_QUOTA = 128L * 1024 * 1024;
    private static final long TOTAL_QUOTA = 2L * 1024 * 1024 * 1024;
    private static final int ACCOUNT_LINK_LIMIT = 64;
    private static final int TOTAL_LINK_LIMIT = 10_000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private final Store store;
    private final Documents documents;

    record Receipt(String code, String name, int bytes, long expires) {}
    record FileInfo(String name, int bytes, long expires) {}
    record FileDownload(String name, byte[] data) {}
    private record Usage(long ownerBytes, long totalBytes, long ownerLinks, long totalLinks) {}

    Deliveries(Store store, Documents documents) {
        this.store = store;
        this.documents = documents;
    }

    static String normalize(String raw) {
        String code = raw.strip().toUpperCase(Locale.ROOT).replace("-", "");
        if (code.length() != 16 || code.chars().anyMatch(c -> ALPHABET.indexOf(c) < 0))
            throw new Problem(404, "Codul nu este valid sau fișierul a expirat.");
        return code;
    }

    private static String makeCode() {
        var code = new StringBuilder(16);
        for (int i = 0; i < 16; i++) code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        return code.toString();
    }

    private static String filename(String value) {
        String name = value.strip();
        if (name.isEmpty() || name.length() > 180 || name.equals(".") || name.equals("..")
            || name.codePoints().anyMatch(c -> Character.isISOControl(c) || c == '/' || c == '\\'))
            throw new Problem(400, "Numele fișierului este invalid.");
        return name;
    }

    Receipt create(Security.Identity user, String rawName, String format, byte[] input) throws Exception {
        String original = filename(rawName);
        if (!format.equals("original") && !format.equals("pdf")) throw new Problem(400, "Format indisponibil.");
        final byte[] contents;
        final String name;
        if (format.equals("pdf")) {
            if (!original.toLowerCase(Locale.ROOT).endsWith(".docx"))
                throw new Problem(400, "Pentru PDF, alege un fișier DOCX.");
            contents = documents.convertDocx(input);
            name = original.substring(0, original.length() - 5) + ".pdf";
        } else {
            contents = input;
            name = original;
        }
        return store.write(db -> {
            lockProject(db, "file-delivery-quota");
            update(db, "DELETE FROM file_delivery WHERE expires<=?", now());
            Usage usage = one(db, r -> new Usage(r.getLong(1), r.getLong(2), r.getLong(3), r.getLong(4)),
                "SELECT COALESCE(SUM(bytes) FILTER (WHERE owner=?),0), COALESCE(SUM(bytes),0), "
                    + "COUNT(*) FILTER (WHERE owner=?), COUNT(*) FROM file_delivery", user.user(), user.user());
            if (usage.ownerLinks() >= ACCOUNT_LINK_LIMIT)
                throw new Problem(429, "Ai atins limita de linkuri active. Dezactivează un link înainte să trimiți alt fișier.");
            if (usage.totalLinks() >= TOTAL_LINK_LIMIT)
                throw new Problem(429, "Sunt prea multe linkuri active. Încearcă mai târziu.");
            if (usage.ownerBytes() + contents.length > ACCOUNT_QUOTA || usage.totalBytes() + contents.length > TOTAL_QUOTA)
                throw new Problem(413, "Spațiul disponibil pentru fișiere trimise este plin.");
            long expires = now() + EXPIRES_AFTER;
            for (int attempt = 0; attempt < 5; attempt++) {
                String code = makeCode();
                if (update(db, "INSERT INTO file_delivery VALUES (?,?,?,?,?,?) ON CONFLICT DO NOTHING",
                    Security.hash(code), user.user(), name, contents, contents.length, expires) == 1) {
                    audit(db, null, user.user(), "file_delivery", "");
                    return new Receipt(code, name, contents.length, expires);
                }
            }
            throw new Problem(503, "Nu am putut genera codul. Încearcă din nou.");
        });
    }

    FileInfo info(String code) throws Exception {
        FileInfo info = store.read(db -> one(db, r -> new FileInfo(r.getString(1), r.getInt(2), r.getLong(3)),
            "SELECT name,bytes,expires FROM file_delivery WHERE code_hash=? AND expires>?", Security.hash(code), now()));
        if (info == null) throw new Problem(404, "Fișierul nu mai este disponibil.");
        return info;
    }

    FileDownload download(String code) throws Exception {
        FileDownload file = store.read(db -> one(db, r -> new FileDownload(r.getString(1), r.getBytes(2)),
            "SELECT name,data FROM file_delivery WHERE code_hash=? AND expires>?", Security.hash(code), now()));
        if (file == null) throw new Problem(404, "Fișierul nu mai este disponibil.");
        return file;
    }

    void revoke(Security.Identity user, String code) throws Exception {
        store.write(db -> {
            if (update(db, "DELETE FROM file_delivery WHERE code_hash=? AND owner=?", Security.hash(code), user.user()) == 0)
                throw new Problem(404, "Link indisponibil.");
            return null;
        });
    }

    void removeExpired() throws Exception {
        store.write(db -> update(db, "DELETE FROM file_delivery WHERE expires<=?", now()));
    }
}
