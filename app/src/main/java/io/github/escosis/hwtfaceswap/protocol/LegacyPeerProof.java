package io.github.escosis.hwtfaceswap.protocol;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;

/** Traditional 01/13 challenge/response only; never creates an application session key. */
final class LegacyPeerProof implements AutoCloseable {
    private byte[] expected;
    private boolean used;

    byte[] request(int version, byte[] serverNonce, SecureRandom random) throws IOException {
        if (used || serverNonce == null || serverNonce.length != 16) throw new Core.Fault("LEGACY_PROOF_CONTEXT_INVALID");
        used = true;
        byte[] material = null, requestProof = null;
        byte[] nonces = new byte[32], versionAndNonce = new byte[18], clientNonce = new byte[16];
        try {
            material = HuaweiCrypto.normalBrProofMaterial(version);
            random.nextBytes(clientNonce);
            System.arraycopy(serverNonce, 0, nonces, 0, 16);
            System.arraycopy(clientNonce, 0, nonces, 16, 16);
            versionAndNonce[0] = (byte) (version >>> 8);
            versionAndNonce[1] = (byte) version;
            System.arraycopy(clientNonce, 0, versionAndNonce, 2, 16);
            requestProof = compute(material, nonces, 0x00);
            expected = compute(material, nonces, 0x10);
            ByteArrayOutputStream body = new ByteArrayOutputStream(54);
            body.write(Core.tlv(1, requestProof));
            body.write(Core.tlv(2, versionAndNonce));
            return body.toByteArray();
        } catch (IOException | RuntimeException failure) {
            close();
            throw failure;
        } finally {
            wipe(material);
            wipe(requestProof);
            wipe(nonces);
            wipe(versionAndNonce);
            wipe(clientNonce);
        }
    }

    void verify(List<TlvView.Part> fields, String diagnosticPrefix) throws IOException {
        try {
            TlvView.Part proof = Wire.unique(fields, 1);
            if (proof == null || proof.value.length != 32) throw new Core.Fault(diagnosticPrefix + "_PROOF_MISSING_OR_LENGTH");
            if (expected == null || !MessageDigest.isEqual(expected, proof.value)) {
                throw new Core.Fault(diagnosticPrefix + "_PROOF_MISMATCH");
            }
        } finally {
            close();
        }
    }

    private static byte[] compute(byte[] material, byte[] nonces, int direction) throws IOException {
        byte[] domainKey = Arrays.copyOf(material, material.length + 2), inner = null;
        domainKey[material.length] = 0x01;
        domainKey[material.length + 1] = (byte) direction;
        try {
            inner = HuaweiCrypto.hmac(domainKey, nonces);
            return HuaweiCrypto.hmac(inner, nonces);
        } finally {
            wipe(domainKey);
            wipe(inner);
        }
    }

    private static void wipe(byte[] bytes) { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
    @Override public void close() { used = true; wipe(expected); expected = null; }
}
