/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package com.hierynomus.smbj.security;

import com.hierynomus.security.Mac;
import com.hierynomus.security.SecurityException;
import com.hierynomus.security.bc.BCSecurityProvider;
import com.hierynomus.security.jce.JceMac;

import java.security.GeneralSecurityException;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Signs with the cryptography of the system, which uses the instructions that the processor has for
 * it. Every packet is signed when the server asks for it (macOS, Windows 11), and Bouncy Castle in
 * Java was slower than the Wi-Fi (#45).
 */
public class OmSecurityProvider extends BCSecurityProvider {
    @Override
    public Mac getMac(String name) {
        try {
            if (name.equalsIgnoreCase("AesCmac")) {
                return new AesCmac();
            } else if (name.equalsIgnoreCase("HmacSHA256")) {
                return new JceMac("HmacSHA256", null, null);
            }
        } catch (GeneralSecurityException | SecurityException e) {
            // Bouncy Castle has all of them.
        }
        return super.getMac(name);
    }

    /** RFC 4493, on top of AES-CBC: the MAC is the last block, with a mask on the last input. */
    static class AesCmac implements Mac {
        private static final int BLOCK = 16;
        private static final int CHUNK = 32 * 1024;

        private final Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
        private final byte[] output = new byte[CHUNK + BLOCK];
        /** What is left to encrypt: always something, because the last block is special. */
        private final byte[] pending = new byte[BLOCK];
        private int pendingLength;

        private SecretKeySpec key;
        private byte[] fullBlockMask;
        private byte[] partialBlockMask;

        AesCmac() throws GeneralSecurityException {}

        @Override
        public void init(byte[] keyBytes) throws SecurityException {
            key = new SecretKeySpec(keyBytes, "AES");
            try {
                cipher.init(Cipher.ENCRYPT_MODE, key, new IvParameterSpec(new byte[BLOCK]));
                byte[] zero = cipher.doFinal(new byte[BLOCK]);
                fullBlockMask = doubled(zero);
                partialBlockMask = doubled(fullBlockMask);
                reset();
            } catch (GeneralSecurityException e) {
                throw new SecurityException(e);
            }
        }

        private static byte[] doubled(byte[] block) {
            byte[] result = new byte[BLOCK];
            int carry = 0;
            for (int i = BLOCK - 1; i >= 0; --i) {
                int value = (block[i] & 0xFF) << 1 | carry;
                result[i] = (byte) value;
                carry = value >> 8;
            }
            if (carry != 0) {
                result[BLOCK - 1] ^= (byte) 0x87;
            }
            return result;
        }

        @Override
        public void update(byte b) {
            update(new byte[] { b }, 0, 1);
        }

        @Override
        public void update(byte[] array) {
            update(array, 0, array.length);
        }

        @Override
        public void update(byte[] array, int offset, int length) {
            while (length > 0) {
                if (pendingLength == BLOCK) {
                    encrypt(pending, 0, BLOCK);
                    pendingLength = 0;
                }
                if (pendingLength == 0 && length > BLOCK) {
                    // Whole blocks, but never the last one.
                    int size = Math.min((length - 1) / BLOCK * BLOCK, CHUNK);
                    encrypt(array, offset, size);
                    offset += size;
                    length -= size;
                    continue;
                }
                int size = Math.min(BLOCK - pendingLength, length);
                System.arraycopy(array, offset, pending, pendingLength, size);
                pendingLength += size;
                offset += size;
                length -= size;
            }
        }

        private void encrypt(byte[] array, int offset, int length) {
            try {
                cipher.update(array, offset, length, output, 0);
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public byte[] doFinal() {
            byte[] mask = fullBlockMask;
            if (pendingLength < BLOCK) {
                Arrays.fill(pending, pendingLength, BLOCK, (byte) 0);
                pending[pendingLength] = (byte) 0x80;
                mask = partialBlockMask;
            }
            for (int i = 0; i < BLOCK; ++i) {
                pending[i] ^= mask[i];
            }
            try {
                return cipher.doFinal(pending, 0, BLOCK);
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(e);
            } finally {
                reset();
            }
        }

        @Override
        public void reset() {
            pendingLength = 0;
            try {
                cipher.init(Cipher.ENCRYPT_MODE, key, new IvParameterSpec(new byte[BLOCK]));
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
