package io.github.escosis.hwtfaceswap.protocol;

import java.io.IOException;
import java.util.List;

/** 旧 Lite 路径的明文能力回复，不作为加密密钥证明。 */
public final class PlainServiceReplyPolicy {
    private PlainServiceReplyPolicy() {}

    public static boolean allows(boolean legacyLiteV1, boolean peerVerified, boolean secureBonded) {
        return legacyLiteV1 && peerVerified && secureBonded;
    }

    public static void validate(List<TlvView.Part> fields) throws IOException {
        TlvView.Part services = Wire.unique(fields, 2);
        if (services == null || services.value.length != 43) throw new Core.Fault("PLAIN_SERVICE_CAPABILITIES_INVALID");
        for (byte flag : services.value) {
            if (flag != 0 && flag != 1) throw new Core.Fault("PLAIN_SERVICE_CAPABILITIES_INVALID");
        }
        for (TlvView.Part field : fields) {
            if (field.tag != 2 && field.tag != 0x7f) throw new Core.Fault("PLAIN_SERVICE_CAPABILITIES_INVALID");
        }
        Long error = Wire.number(fields, 0x7f);
        if (error != null && error != 0 && error != 100000) throw new Core.Fault("SERVICE_CAPABILITIES_REJECTED");
    }
}
