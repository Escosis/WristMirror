package io.github.escosis.hwtfaceswap.protocol;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.List;

/** 旧式 BLE：先验证对端证明，再只读查询绑定状态。 */
public final class LegacyGattProbe implements AutoCloseable {
    public static final int SERVICE = 1;
    public enum Phase {
        NEW(-1), LEGACY_GATT_AUTH(0x13), PEER_VERIFIED(-1), LEGACY_GATT_BIND_STATUS(0x0f), LEGACY_GATT_BIND_WRITE(0x0e), CLOSED(-1);
        public final int command;
        Phase(int command) { this.command = command; }
    }

    private final long epoch;
    private final int version;
    private final LinkCapabilities caps;
    private final LegacyPeerProof proof = new LegacyPeerProof();
    private Phase phase = Phase.NEW;

    public LegacyGattProbe(long epoch, LinkCapabilities caps) throws IOException {
        this.epoch = epoch;
        this.caps = caps;
        version = caps.legacyGattAuthVersion();
    }

    public int version() { return version; }
    public Phase phase() { return phase; }
    public boolean expects(long owner, int service, int command) {
        return owner == epoch && service == SERVICE && phase.command >= 0 && phase.command == command;
    }

    public byte[] start(SecureRandom random) throws IOException {
        if (phase != Phase.NEW) throw new Core.Fault("LEGACY_GATT_PHASE_INVALID");
        try {
            byte[] request = proof.request(version, caps.serverNonce, random);
            phase = Phase.LEGACY_GATT_AUTH;
            return request;
        } catch (IOException | RuntimeException failure) {
            close();
            throw failure;
        }
    }

    public void verifyPeer(long owner, List<TlvView.Part> fields) throws IOException {
        if (!expects(owner, SERVICE, 0x13)) throw new Core.Fault("LEGACY_GATT_REPLY_UNOWNED");
        try {
            requireUnwrapped(fields);
            Long error = Wire.number(fields, 0x7f);
            if (error != null && error != 0 && error != 100000) throw new Core.Fault("LEGACY_GATT_AUTH_REJECTED");
            proof.verify(fields, "LEGACY_GATT");
            phase = Phase.PEER_VERIFIED;
        } catch (IOException | RuntimeException failure) {
            close();
            throw failure;
        }
    }

    /** 01/0F 请求；六位标识由本应用生成，不读取其他应用凭据。 */
    public byte[] bindingQuery(long owner, String localIdentity) throws IOException {
        if (owner != epoch || phase != Phase.PEER_VERIFIED) throw new Core.Fault("LEGACY_GATT_PROOF_REQUIRED");
        if (localIdentity == null || !localIdentity.matches("[0-9A-Fa-f]{6}")) throw new Core.Fault("LEGACY_GATT_LOCAL_ID_INVALID");
        ByteArrayOutputStream out = new ByteArrayOutputStream(34);
        out.write(Core.tlv(1, new byte[0]));
        out.write(Core.tlv(3, localIdentity.getBytes(StandardCharsets.US_ASCII)));
        out.write(Core.tlv(4, new byte[]{2}));
        out.write(Core.tlv(5, new byte[0]));
        out.write(Core.tlv(7, "phoneIdentify".getBytes(StandardCharsets.US_ASCII)));
        out.write(Core.tlv(9, new byte[0]));
        phase = Phase.LEGACY_GATT_BIND_STATUS;
        return out.toByteArray();
    }

    /** 观察绑定状态；是否写入由调用方决定。 */
    public String observeBinding(long owner, List<TlvView.Part> fields) throws IOException {
        if (!expects(owner, SERVICE, 0x0f)) throw new Core.Fault("LEGACY_GATT_REPLY_UNOWNED");
        requireUnwrapped(fields);
        if (Wire.unique(fields, 0x7f) != null) throw new Core.Fault("LEGACY_GATT_BIND_REJECTED");
        Long status = Wire.number(fields, 1), info = Wire.number(fields, 2);
        if (status == null || (status != 0 && status != 1)) throw new Core.Fault("LEGACY_GATT_BIND_REPLY_INVALID");
        return status == 0 ? "LEGACY_GATT_BIND_REQUIRED" :
                info != null && info == 1 ? "LEGACY_GATT_BIND_RESUME_UNVERIFIED" : "LEGACY_GATT_BIND_OWNER_UNCONFIRMED";
    }

    public void beginBindWrite(long owner) throws IOException {
        if (owner != epoch || phase != Phase.LEGACY_GATT_BIND_STATUS) throw new Core.Fault("LEGACY_GATT_PROOF_REQUIRED");
        phase = Phase.LEGACY_GATT_BIND_WRITE;
    }

    private static void requireUnwrapped(List<TlvView.Part> fields) throws IOException {
        for (TlvView.Part part : fields) {
            if (part.tag >= 0x7c && part.tag <= 0x7e) throw new Core.Fault("LEGACY_GATT_APP_ENVELOPE_UNSUPPORTED");
        }
    }

    @Override public void close() { phase = Phase.CLOSED; proof.close(); }
}
