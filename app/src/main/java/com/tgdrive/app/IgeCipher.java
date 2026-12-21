package com.tgdrive.app;

import java.security.GeneralSecurityException;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * AES-IGE (the block mode MTProto uses), built on the platform's hardware-accelerated AES.
 *
 * Telethon falls back to a pure-Python AES when the native "cryptg" package is missing, which
 * makes uploads and downloads crawl on a phone. python/cryptg.py exposes this class under
 * cryptg's API so Telethon picks it up automatically.
 */
public final class IgeCipher {
    private IgeCipher() {}

    public static byte[] encrypt(byte[] plain, byte[] key, byte[] iv) {
        return run(plain, key, iv, true);
    }

    public static byte[] decrypt(byte[] cipher, byte[] key, byte[] iv) {
        return run(cipher, key, iv, false);
    }

    private static byte[] run(byte[] in, byte[] key, byte[] iv, boolean encrypt) {
        if (iv.length != 32) {
            throw new IllegalArgumentException("IGE iv must be 32 bytes");
        }
        if (in.length % 16 != 0) {
            throw new IllegalArgumentException("IGE data length must be a multiple of 16");
        }
        try {
            Cipher aes = Cipher.getInstance("AES/ECB/NoPadding");
            aes.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key, "AES"));

            byte[] out = new byte[in.length];
            byte[] a = new byte[16]; // iv1
            byte[] b = new byte[16]; // iv2
            byte[] x = new byte[16];
            byte[] t = new byte[16];
            System.arraycopy(iv, 0, a, 0, 16);
            System.arraycopy(iv, 16, b, 0, 16);

            for (int off = 0; off < in.length; off += 16) {
                if (encrypt) {
                    // c = E(p ^ iv1) ^ iv2 ; iv1 = c ; iv2 = p
                    for (int j = 0; j < 16; j++) x[j] = (byte) (in[off + j] ^ a[j]);
                    check(aes.update(x, 0, 16, t, 0));
                    for (int j = 0; j < 16; j++) out[off + j] = (byte) (t[j] ^ b[j]);
                    System.arraycopy(out, off, a, 0, 16);
                    System.arraycopy(in, off, b, 0, 16);
                } else {
                    // p = D(c ^ iv2) ^ iv1 ; iv1 = c ; iv2 = p
                    for (int j = 0; j < 16; j++) x[j] = (byte) (in[off + j] ^ b[j]);
                    check(aes.update(x, 0, 16, t, 0));
                    for (int j = 0; j < 16; j++) out[off + j] = (byte) (t[j] ^ a[j]);
                    System.arraycopy(in, off, a, 0, 16);
                    System.arraycopy(out, off, b, 0, 16);
                }
            }
            return out;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES failure: " + e.getMessage(), e);
        }
    }

    private static void check(int produced) {
        if (produced != 16) {
            throw new IllegalStateException("AES block produced " + produced + " bytes");
        }
    }
}
