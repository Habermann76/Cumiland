package com.cumiland;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * sha256-crypt ($5$) wie in glibc/OpenSSL - noetig fuer den
 * GL.iNet-Login-Hash (challenge -> passwd -5 -> sha256(user:crypt:nonce)).
 * Implementierung nach Drepper SHA-crypt Spec.
 */
public class Sha256Crypt {

    private static final char[] B64 =
            "./0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".toCharArray();
    private static final int ROUNDS = 5000;
    private static final int DSIZE = 32;
    private static final int[] TRANSPOSE = {
            20, 10, 0, 11, 1, 21, 2, 22, 12, 23, 13, 3, 14, 4, 24, 5,
            25, 15, 26, 16, 6, 17, 7, 27, 8, 28, 18, 29, 19, 9, 30, 31
    };

    private static MessageDigest md() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /** Digest wiederholt/gekuerzt auf len Bytes (Spec Schritt 9/10, 16, 20). */
    private static byte[] stretch(byte[] digest, int len) {
        byte[] out = new byte[len];
        int off = 0;
        while (off < len) {
            int n = Math.min(DSIZE, len - off);
            System.arraycopy(digest, 0, out, off, n);
            off += n;
        }
        return out;
    }

    /** password/salt so oft wiederholen, dass len Bytes entstehen (Schritt 14/18). */
    private static byte[] repeatTo(byte[] unit, int len) {
        byte[] out = new byte[len];
        int off = 0;
        while (off < len) {
            int n = Math.min(unit.length, len - off);
            System.arraycopy(unit, 0, out, off, n);
            off += n;
        }
        return out;
    }

    public static String crypt5(String password, String salt) {
        byte[] pw = password.getBytes(StandardCharsets.UTF_8);
        String s = salt;
        int cut = s.indexOf('$');
        if (cut >= 0) s = s.substring(0, cut);
        if (s.length() > 16) s = s.substring(0, 16);
        byte[] st = s.getBytes(StandardCharsets.UTF_8);

        // Digest B: pw + salt + pw
        MessageDigest b = md();
        b.update(pw); b.update(st); b.update(pw);
        byte[] digestB = b.digest();

        // Digest A: pw + salt (kein magic!), dann B-Bytes je PW-Laenge,
        // danach je Bit von len(pw): 1 -> digestB, 0 -> password
        MessageDigest a = md();
        a.update(pw); a.update(st);
        a.update(stretch(digestB, pw.length));
        for (int bits = pw.length; bits != 0; bits >>= 1) {
            if ((bits & 1) != 0) a.update(digestB); else a.update(pw);
        }
        byte[] A = a.digest();

        // DP: password pro Byte wiederholt -> P = stretch(sha256(...), len(pw))
        MessageDigest dp = md();
        dp.update(repeatTo(pw, pw.length * pw.length));
        byte[] P = stretch(dp.digest(), pw.length);

        // DS: salt (16 + erstes Byte von A) mal wiederholt -> S
        MessageDigest ds = md();
        ds.update(repeatTo(st, st.length * (16 + (A[0] & 0xff))));
        byte[] S = java.util.Arrays.copyOf(ds.digest(), st.length);

        // Runden
        for (int r = 0; r < ROUNDS; r++) {
            MessageDigest c = md();
            if ((r & 1) != 0) c.update(P); else c.update(A);
            if (r % 3 != 0) c.update(S);
            if (r % 7 != 0) c.update(P);
            if ((r & 1) != 0) c.update(A); else c.update(P);
            A = c.digest();
        }

        // Transposition (passlib _256_transpose_map) + little-endian ab64
        byte[] t = new byte[32];
        for (int i = 0; i < 32; i++) t[i] = A[TRANSPOSE[i]];
        StringBuilder out = new StringBuilder(43);
        for (int i = 0; i < 32; i += 3) {
            int rem = Math.min(3, 32 - i);
            long v = t[i] & 0xffL;
            if (rem > 1) v |= (t[i + 1] & 0xffL) << 8;
            if (rem > 2) v |= (t[i + 2] & 0xffL) << 16;
            int n = rem == 3 ? 4 : 3;
            for (int k = 0; k < n; k++) {
                out.append(B64[(int) (v & 0x3f)]);
                v >>= 6;
            }
        }
        return "$5$" + s + "$" + out;
    }

    public static String sha256Hex(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder h = new StringBuilder(64);
            for (byte b : d) h.append(String.format("%02x", b));
            return h.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
