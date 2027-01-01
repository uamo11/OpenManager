/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package com.hierynomus.smbj.auth;

import com.hierynomus.asn1.types.primitive.ASN1ObjectIdentifier;
import com.hierynomus.msdtyp.MsDataTypes;
import com.hierynomus.ntlm.functions.NtlmFunctions;
import com.hierynomus.ntlm.messages.NtlmNegotiate;
import com.hierynomus.protocol.commons.buffer.Buffer;
import com.hierynomus.protocol.commons.buffer.Endian;
import com.hierynomus.smbj.SmbConfig;
import com.hierynomus.smbj.common.SMBRuntimeException;
import com.hierynomus.smbj.connection.ConnectionContext;
import com.hierynomus.spnego.NegTokenInit;
import com.hierynomus.spnego.NegTokenTarg;
import com.hierynomus.spnego.SpnegoException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

/**
 * NTLMv2 as [MS-NLMP] describes it. That of SMBJ 0.11.5 signs its messages (the MIC) with the wrong
 * key and over the wrong bytes, and puts the signature in the wrong place: Windows and Samba don't
 * mind, macOS answers STATUS_LOGON_FAILURE (#44). SMBJ 0.12 fixed it but can't sign in as a guest.
 */
public class OmNtlmAuthenticator implements Authenticator {
    private static final ASN1ObjectIdentifier NTLMSSP =
            new ASN1ObjectIdentifier("1.3.6.1.4.1.311.2.2.10");

    private static final byte[] SIGNATURE =
            "NTLMSSP\0".getBytes(StandardCharsets.US_ASCII);

    private static final int FLAG_SIGN = 0x00000010;
    private static final int FLAG_SEAL = 0x00000020;
    private static final int FLAG_ALWAYS_SIGN = 0x00008000;
    private static final int FLAG_VERSION = 0x02000000;
    private static final int FLAG_128 = 0x20000000;
    private static final int FLAG_KEY_EXCH = 0x40000000;
    private static final int FLAG_56 = 0x80000000;

    private static final int AV_EOL = 0;
    private static final int AV_NB_COMPUTER_NAME = 1;
    private static final int AV_DNS_COMPUTER_NAME = 3;
    private static final int AV_FLAGS = 6;
    private static final int AV_TIMESTAMP = 7;
    private static final int AV_TARGET_NAME = 9;

    private static final int AV_FLAG_MIC = 0x2;

    /** Up to the version, which is always there (all zeros if it wasn't negotiated), and the MIC. */
    private static final int MIC_OFFSET = 72;
    private static final int PAYLOAD_OFFSET = MIC_OFFSET + 16;

    public static class Factory
            implements com.hierynomus.protocol.commons.Factory.Named<Authenticator> {
        @Override
        public String getName() {
            return NTLMSSP.getValue();
        }

        @Override
        public Authenticator create() {
            return new OmNtlmAuthenticator();
        }
    }

    /** For anonymous sessions, which have nothing to sign. */
    private final NtlmAuthenticator anonymousAuthenticator = new NtlmAuthenticator();

    private NtlmFunctions functions;
    private Random random;
    private String workstation;

    private byte[] negotiateMessage;
    private byte[] mechListMic;
    private boolean completed;

    @Override
    public void init(SmbConfig config) {
        anonymousAuthenticator.init(config);
        random = config.getRandomProvider();
        functions = new NtlmFunctions(random, config.getSecurityProvider());
        workstation = config.getWorkStationName();
    }

    @Override
    public boolean supports(AuthenticationContext context) {
        return context.getClass().equals(AuthenticationContext.class);
    }

    @Override
    public AuthenticateResponse authenticate(AuthenticationContext context, byte[] gssToken,
                                             ConnectionContext connectionContext)
            throws IOException {
        if (context.getUsername().isEmpty()) {
            return anonymousAuthenticator.authenticate(context, gssToken, connectionContext);
        }
        if (completed) {
            return null;
        }
        try {
            if (negotiateMessage == null) {
                Buffer.PlainBuffer buffer = new Buffer.PlainBuffer(Endian.LE);
                new NtlmNegotiate().write(buffer);
                negotiateMessage = buffer.getCompactData();
                NegTokenInit token = new NegTokenInit();
                token.addSupportedMech(NTLMSSP);
                token.setMechToken(negotiateMessage);
                Buffer.PlainBuffer tokenBuffer = new Buffer.PlainBuffer(Endian.LE);
                token.write(tokenBuffer);
                return new AuthenticateResponse(tokenBuffer.getCompactData());
            }
            byte[] challengeMessage = new NegTokenTarg().read(gssToken).getResponseToken();
            if (challengeMessage == null) {
                throw new IOException("The server sent no NTLM challenge");
            }
            AuthenticateResponse response = new AuthenticateResponse();
            byte[] authenticateMessage;
            try {
                authenticateMessage = answer(context, challengeMessage, response);
            } catch (Buffer.BufferException e) {
                throw new IOException(e);
            }
            response.setNegToken(der(0xA1, der(0x30,
                    der(0xA2, der(0x04, authenticateMessage)),
                    der(0xA3, der(0x04, mechListMic)))));
            completed = true;
            return response;
        } catch (SpnegoException e) {
            throw new SMBRuntimeException(e);
        }
    }

    private byte[] answer(AuthenticationContext context, byte[] challengeMessage,
                          AuthenticateResponse response) throws Buffer.BufferException {
        Buffer.PlainBuffer challenge = new Buffer.PlainBuffer(challengeMessage, Endian.LE);
        challenge.rpos(20);
        // Those that it chose from the ones offered.
        int flags = (int) challenge.readUInt32()
                & ((int) NtlmNegotiate.DEFAULT_FLAGS | FLAG_VERSION);
        byte[] serverChallenge = challenge.readRawBytes(8);
        challenge.rpos(40);
        int targetInfoLength = challenge.readUInt16();
        challenge.skip(2);
        int targetInfoOffset = challenge.readUInt32AsInt();

        // What the server says of itself goes back as it came, plus that there is a MIC.
        Buffer.PlainBuffer targetInfo = new Buffer.PlainBuffer(Endian.LE);
        long avFlags = 0;
        byte[] timestamp = null;
        String dnsComputerName = null;
        if (targetInfoLength > 0) {
            challenge.rpos(targetInfoOffset);
            while (challenge.available() >= 4) {
                int id = challenge.readUInt16();
                byte[] value = challenge.readRawBytes(challenge.readUInt16());
                if (id == AV_EOL) {
                    break;
                }
                switch (id) {
                    case AV_FLAGS:
                        avFlags = new Buffer.PlainBuffer(value, Endian.LE).readUInt32();
                        continue;
                    case AV_TARGET_NAME:
                        continue;
                    case AV_NB_COMPUTER_NAME:
                        response.setNetBiosName(new String(value, StandardCharsets.UTF_16LE));
                        break;
                    case AV_DNS_COMPUTER_NAME:
                        dnsComputerName = new String(value, StandardCharsets.UTF_16LE);
                        break;
                    case AV_TIMESTAMP:
                        timestamp = value;
                        break;
                    default:
                        break;
                }
                putAvPair(targetInfo, id, value);
            }
        }
        Buffer.PlainBuffer avFlagsBuffer = new Buffer.PlainBuffer(Endian.LE);
        avFlagsBuffer.putUInt32(avFlags | AV_FLAG_MIC);
        putAvPair(targetInfo, AV_FLAGS, avFlagsBuffer.getCompactData());
        if (dnsComputerName != null && !dnsComputerName.isEmpty()) {
            putAvPair(targetInfo, AV_TARGET_NAME, NtlmFunctions.unicode("cifs/" + dnsComputerName));
        }
        putAvPair(targetInfo, AV_EOL, new byte[0]);

        String domain = context.getDomain() != null ? context.getDomain() : "";
        // Not in the language of the phone: in Turkish the upper case of "i" is another letter.
        byte[] responseKey = functions.NTOWFv2(String.valueOf(context.getPassword()),
                context.getUsername().toUpperCase(Locale.ROOT), domain);
        byte[] clientChallenge = new byte[8];
        random.nextBytes(clientChallenge);
        Buffer.PlainBuffer blob = new Buffer.PlainBuffer(Endian.LE);
        blob.putUInt16(0x0101);
        blob.putRawBytes(new byte[6]);
        if (timestamp != null && timestamp.length == 8) {
            blob.putRawBytes(timestamp);
        } else {
            blob.putLong(MsDataTypes.nowAsFileTime());
        }
        blob.putRawBytes(clientChallenge);
        blob.putRawBytes(new byte[4]);
        blob.putRawBytes(targetInfo.getCompactData());
        blob.putRawBytes(new byte[4]);
        byte[] blobBytes = blob.getCompactData();
        byte[] proof = functions.hmac_md5(responseKey, serverChallenge, blobBytes);
        byte[] ntResponse = Arrays.copyOf(proof, proof.length + blobBytes.length);
        System.arraycopy(blobBytes, 0, ntResponse, proof.length, blobBytes.length);
        byte[] lmResponse = new byte[24];

        byte[] sessionBaseKey = functions.hmac_md5(responseKey, proof);
        byte[] sessionKey = sessionBaseKey;
        byte[] encryptedSessionKey = new byte[0];
        if ((flags & FLAG_KEY_EXCH) != 0
                && (flags & (FLAG_SIGN | FLAG_SEAL | FLAG_ALWAYS_SIGN)) != 0) {
            sessionKey = new byte[16];
            random.nextBytes(sessionKey);
            encryptedSessionKey = functions.encryptRc4(sessionBaseKey, sessionKey);
        }
        response.setSessionKey(sessionKey);
        mechListMic = signMechList(sessionKey, flags);

        byte[][] fields = {
                lmResponse, ntResponse, NtlmFunctions.unicode(domain),
                NtlmFunctions.unicode(context.getUsername()), NtlmFunctions.unicode(workstation),
                encryptedSessionKey
        };
        Buffer.PlainBuffer message = new Buffer.PlainBuffer(Endian.LE);
        message.putRawBytes(SIGNATURE);
        message.putUInt32(3);
        int offset = PAYLOAD_OFFSET;
        for (byte[] field : fields) {
            message.putUInt16(field.length);
            message.putUInt16(field.length);
            message.putUInt32(offset);
            offset += field.length;
        }
        message.putUInt32(flags & 0xFFFFFFFFL);
        message.putRawBytes((flags & FLAG_VERSION) != 0
                ? new byte[] { 6, 1, (byte) 0xB0, 0x1D, 0, 0, 0, 15 } : new byte[8]);
        message.putRawBytes(new byte[16]);
        for (byte[] field : fields) {
            message.putRawBytes(field);
        }
        byte[] messageBytes = message.getCompactData();
        byte[] mic = functions.hmac_md5(sessionKey, negotiateMessage, challengeMessage,
                messageBytes);
        System.arraycopy(mic, 0, messageBytes, MIC_OFFSET, mic.length);
        return messageBytes;
    }

    /**
     * The signature of the offered mechanisms, which has to be there when the messages have a MIC:
     * Samba asks for it otherwise. [MS-NLMP] 3.4.4.2, for the first message.
     */
    private byte[] signMechList(byte[] sessionKey, int flags) {
        byte[] mechList = der(0x30, new byte[] {
                0x06, 0x0A, 0x2B, 0x06, 0x01, 0x04, 0x01, (byte) 0x82, 0x37, 0x02, 0x02, 0x0A
        });
        byte[] sequenceNumber = new byte[4];
        byte[] checksum = Arrays.copyOf(functions.hmac_md5(
                deriveKey(sessionKey, "signing"), sequenceNumber, mechList), 8);
        if ((flags & FLAG_KEY_EXCH) != 0) {
            byte[] sealingKey = sessionKey;
            if ((flags & FLAG_128) == 0) {
                sealingKey = Arrays.copyOf(sessionKey, (flags & FLAG_56) != 0 ? 7 : 5);
            }
            checksum = functions.encryptRc4(deriveKey(sealingKey, "sealing"), checksum);
        }
        byte[] signature = new byte[16];
        signature[0] = 1;
        System.arraycopy(checksum, 0, signature, 4, checksum.length);
        return signature;
    }

    private byte[] deriveKey(byte[] key, String use) {
        try {
            // smbj's security provider only knows the digests that it uses, and MD5 isn't one.
            MessageDigest md5 = MessageDigest.getInstance("MD5");
            md5.update(key);
            md5.update(("session key to client-to-server " + use + " key magic constant\0")
                    .getBytes(StandardCharsets.US_ASCII));
            return md5.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new SMBRuntimeException(e);
        }
    }

    private static byte[] der(int tag, byte[]... contents) {
        int length = 0;
        for (byte[] content : contents) {
            length += content.length;
        }
        Buffer.PlainBuffer buffer = new Buffer.PlainBuffer(Endian.BE);
        buffer.putByte((byte) tag);
        if (length < 0x80) {
            buffer.putByte((byte) length);
        } else if (length < 0x100) {
            buffer.putByte((byte) 0x81);
            buffer.putByte((byte) length);
        } else {
            buffer.putByte((byte) 0x82);
            buffer.putUInt16(length);
        }
        for (byte[] content : contents) {
            buffer.putRawBytes(content);
        }
        return buffer.getCompactData();
    }

    private static void putAvPair(Buffer.PlainBuffer buffer, int id, byte[] value) {
        buffer.putUInt16(id);
        buffer.putUInt16(value.length);
        buffer.putRawBytes(value);
    }

    @Override
    public String toString() {
        return "OmNtlmAuthenticator";
    }
}
