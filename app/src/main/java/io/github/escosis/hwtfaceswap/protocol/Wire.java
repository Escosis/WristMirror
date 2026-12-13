package io.github.escosis.hwtfaceswap.protocol;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.HashSet;

/** 独立处理原生运动健康 TLV 数据体与观察；不含 Android、厂商调用、帧封装、加密或 app-ID 猜测。 */
public final class Wire {
    /** TLV 最多 64 KiB，加上原生服务与命令字节后仍小于 65 KiB。 */
    public static final int MAX_NATIVE_PACKET_BYTES = TlvView.MAX_BYTES + 2;
    private static final int MAX_TEXT_BYTES = 32;
    // WATCH 4 Pro 的现代列表观察到 type 08 的 65–92 字节编号。只对读列表提供有界兼容，不改命令文本上限。
    private static final int MAX_EXTENDED_LIST_ID_BYTES = 128;
    // 单容器的字段上限不等于多条目列表的累计上限；累计节点仍有独立硬预算。
    private static final int MAX_TOTAL_FACE_FIELDS = 4096;

    private Wire() {}

    /** Exact business dispatch policy used before the existing session-envelope verification. */
    public static boolean businessPacket(int service, int command) {
        return service == 0x27 && (command == 1 || command == 2 || command == 3 || command == 5 || command == 6) ||
                service == 0x28 && (command == 2 || command == 3 || command == 4 || command == 5 || command == 6 || command == 7 || command == 8);
    }

    /** Bounded P2P control metadata only; payload tag7 is represented solely by its length. */
    public static String p2pMetadata(byte[] body) throws IOException {
        List<TlvView.Part> fields = TlvView.decode(body);
        TlvView.Part payload = unique(fields, 7);
        return "inner_command=" + numberObservation(fields, 1) + " sequence=" + numberObservation(fields, 2) +
                " source_package=" + packageObservation(unique(fields, 3)) +
                " target_package=" + packageObservation(unique(fields, 4)) +
                " data_bytes=" + (payload == null ? "absent" : Integer.toString(payload.value.length)) +
                " response_code=" + numberObservation(fields, 8) + " payload_not_logged=true handler=unregistered_no_ack";
    }

    private static String numberObservation(List<TlvView.Part> fields, int tag) {
        try { return String.valueOf(number(fields, tag)); } catch (IOException ignored) { return "invalid"; }
    }

    private static String packageObservation(TlvView.Part part) {
        if (part == null) return "absent";
        if (part.value.length == 0) return "empty";
        if (part.value.length > 80) return "overlong";
        for (byte b : part.value) if ((b & 255) > 127) return "non_ascii";
        String value = new String(part.value, StandardCharsets.US_ASCII);
        return value.matches("[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)+") ? value : "invalid";
    }

    /** 仅生成 TLV 数据体；原生命令与传输层另行提供 0x27/0x03 及原有帧封装。 */
    public static byte[] operation(String id, String ver) throws IOException {
        Core.resource(id, ver);
        return installedOperation(id, ver, 1);
    }

    /** Activation only: preserve the exact ID and original version from the owned modern list. */
    public static byte[] activation(TlvView.Face face) throws IOException {
        if (!FacePolicy.canActivate(face)) throw new Core.Fault("SELECT_EXISTING_ACTIVATABLE_FACE");
        return FacePolicy.canActivateExtendedId(face) || FacePolicy.observedEmptyVersion(face)
                ? installedOperation(face.id, face.version, 1) : operation(face.id, face.version);
    }

    private static byte[] installedOperation(String id, String ver, int op) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        append(out, 1, id.getBytes(StandardCharsets.US_ASCII));
        append(out, 2, ver.getBytes(StandardCharsets.US_ASCII));
        append(out, 3, new byte[] { (byte) op });
        return out.toByteArray();
    }

    /** 原生删除使用实际已安装版本与 op2，绝不上传文件或追加授权。 */
    public static byte[] deletion(String id, String ver) throws IOException {
        Core.resource(id, ver);
        return installedOperation(id, ver, 2);
    }

    /** Only a verified, explicitly empty installed version may produce an empty tag 02. */
    public static byte[] deletion(TlvView.Face face) throws IOException {
        if (!FacePolicy.canDelete(face)) throw new Core.Fault("SELECT_EXISTING_DELETABLE_FACE");
        return FacePolicy.observedEmptyVersion(face)
                ? installedOperation(face.id, face.version, 2) : deletion(face.id, face.version);
    }

    /** 原生 0x27/0x01 数据体；不请求或编造未知的 mode/sync 字段。 */
    public static byte[] params() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int tag : new int[] { 1, 2, 3, 4, 5, 0x14, 0x15 }) {
            append(out, tag, new byte[0]);
        }
        return out.toByteArray();
    }

    /** 原生 0x27/0x02 数据体；保留调用方真实的 serverMode，包括模式 2。 */
    public static byte[] list(int serverMode) throws IOException {
        if (serverMode < 1 || serverMode > 3) throw new Core.Fault("LIST_SERVER_MODE_INVALID");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        append(out, 1, new byte[0]);
        append(out, 6, new byte[] { (byte) serverMode });
        return out.toByteArray();
    }

    private static void append(ByteArrayOutputStream out, int tag, byte[] value) throws IOException {
        byte[] field = Core.tlv(tag, value);
        out.write(field, 0, field.length);
    }

    /**
     * 解码恰好以服务与命令两个字节开头的原生数据包。
     * 仅在 Environment.sIsAarInTheme 为 false 时使用，该检查由适配层负责；
     * 本工具绝不猜测或跳过 appId、加密封装或其他帧格式。
     */
    public static List<TlvView.Part> fields(byte[] nativePacket, int service, int command) throws IOException {
        if (service < 0 || service > 255 || command < 0 || command > 255) {
            throw new Core.Fault("WIRE_SERVICE_COMMAND_INVALID");
        }
        if (nativePacket == null || nativePacket.length < 2) {
            throw new Core.Fault("WIRE_PACKET_TRUNCATED");
        }
        if (nativePacket.length > MAX_NATIVE_PACKET_BYTES) {
            throw new Core.Fault("WIRE_PACKET_BYTES_LIMIT");
        }
        byte[] snapshot = nativePacket.clone();
        if ((snapshot[0] & 255) != service || (snapshot[1] & 255) != command) {
            throw new Core.Fault("WIRE_PACKET_HEADER_MISMATCH");
        }
        return TlvView.decode(Arrays.copyOfRange(snapshot, 2, snapshot.length));
    }

    /** 缺失字段返回 null；请求标签重复或公开输入格式非法时明确报错。 */
    public static TlvView.Part unique(List<TlvView.Part> fields, int tag) throws IOException {
        if (tag < 0 || tag > 255) throw new Core.Fault("WIRE_TAG_INVALID");
        validateParts(fields);
        TlvView.Part found = null;
        for (TlvView.Part field : fields) {
            if (field.tag != tag) continue;
            if (found != null) throw new Core.Fault("WIRE_DUPLICATE_TAG");
            found = field;
        }
        return found;
    }

    /** 非空且长度有界的 UTF-8 文本；不静默截断、不强制转换数字，也不替换非法字节。 */
    public static String text(List<TlvView.Part> fields, int tag) throws IOException {
        return text(unique(fields, tag));
    }

    public static boolean overlongText(TlvView.Part field) { return bytes(field) > MAX_TEXT_BYTES; }

    private static String text(TlvView.Part field) throws IOException {
        if (field == null) return null;
        if (field.value.length == 0 || field.value.length > MAX_TEXT_BYTES) {
            throw new Core.Fault("WIRE_TEXT_LENGTH_INVALID");
        }
        return Core.utf8(field.value);
    }

    /** 1..4 字节大端无符号数值；缺失时保持 null，绝不默认成零。 */
    public static Long number(List<TlvView.Part> fields, int tag) throws IOException {
        TlvView.Part field = unique(fields, tag);
        return field == null ? null : Long.valueOf(Core.number(field.value));
    }

    /**
     * 已观察到的列表结构为唯一 root81 → 重复 82 → 唯一 03/04/05 与可选 07。
     * 缺失 root81 不等于空列表；存在但为空的 root81 才是有效的空列表。
     * 每个条目需要非空 ID、版本文本及类型数值，可选 07 可以缺失。
     * 其他标签仅保留为观察，不猜测容器或资源身份。
     * 共享节点预算覆盖根字段、82 条目及条目字段，而非只限制每一层。
     * 不符合 Core.resource 的有效文本仍可显示为不支持的条目；
     * 所选替换目标另由 VersionPolicy/Core.resource 校验。
     */
    public static List<TlvView.Face> faces(List<TlvView.Part> fields) throws IOException {
        return readFaces(fields, false).faces;
    }

    /** Separates complete operation targets from identities observed without a version. */
    public static final class FaceListObservation {
        public final List<TlvView.Face> faces;
        public final List<IncompleteFace> incompleteEntries;
        public final int extendedIdRows, unknownEntries;
        private FaceListObservation(List<TlvView.Face> faces, List<IncompleteFace> incomplete, int extendedIdRows, int unknownEntries) {
            this.faces = Collections.unmodifiableList(new ArrayList<TlvView.Face>(faces));
            this.incompleteEntries = Collections.unmodifiableList(new ArrayList<IncompleteFace>(incomplete));
            this.extendedIdRows = extendedIdRows;
            this.unknownEntries = unknownEntries;
        }
        public boolean complete() { return incompleteEntries.isEmpty() && (extendedIdRows == 0 || unknownEntries == 0); }
        /** null 表示不能核实每一行的 ID；已知但缺版本的行仍占用其 ID。 */
        public Set<String> partialInventoryIds() {
            if (unknownEntries != 0 || hasOverlongText()) return null;
            Set<String> ids = new HashSet<String>();
            for (TlvView.Face face : faces) {
                if (!observedFace(face)) return null;
                ids.add(resourceIdKey(face.id));
            }
            for (IncompleteFace entry : incompleteEntries) {
                if (entry.representedWithEmptyVersion) continue;
                if (entry.observedId == null || entry.missingId) return null;
                ids.add(resourceIdKey(entry.observedId));
            }
            return Collections.unmodifiableSet(ids);
        }
        /** 重复身份仅影响对应目标，不影响占用集合。 */
        public Set<String> ambiguousIds() {
            Set<String> seen = new HashSet<String>(), duplicates = new HashSet<String>();
            for (TlvView.Face face : faces) {
                String key = resourceIdKey(face.id);
                if (!seen.add(key)) duplicates.add(key);
            }
            for (IncompleteFace entry : incompleteEntries) {
                if (entry.representedWithEmptyVersion || entry.observedId == null) continue;
                String key = resourceIdKey(entry.observedId);
                if (!seen.add(key)) duplicates.add(key);
            }
            return Collections.unmodifiableSet(duplicates);
        }
        /** Counts current markers not represented in faces; -1 means at least one is unknown. */
        public int incompleteCurrentCount() {
            int count = 0;
            for (IncompleteFace entry : incompleteEntries) {
                if (entry.representedWithEmptyVersion) continue;
                if (!observedUnsignedNumber(entry.observedType)) return -1;
                if ((entry.observedType & FacePolicy.CURRENT) != 0) count++;
            }
            return count;
        }
        public boolean hasOverlongText() {
            for (IncompleteFace entry : incompleteEntries) if (entry.overlongText()) return true;
            return false;
        }
    }

    /** Conservatively compare numeric identities for conflicts/absence; never rewrite a transmitted ID. */
    public static String resourceIdKey(String id) {
        return id.matches("[0-9]{1,32}") ? id.replaceFirst("^0+(?!$)", "") : id;
    }

    /** Incomplete entries are not complete resource keys, but can establish ID occupancy. */
    public static final class IncompleteFace {
        public final int index, idBytes, versionBytes;
        public final boolean missingId, missingVersion, missingType;
        public final String tags, observedId;
        public final Long observedType;
        public final boolean representedWithEmptyVersion;
        private IncompleteFace(int index, String id, int idBytes, int versionBytes, Long type, String tags,
                               boolean representedWithEmptyVersion) {
            this.index = index; this.idBytes = idBytes; this.versionBytes = versionBytes;
            missingId = idBytes <= 0; missingVersion = versionBytes <= 0; missingType = type == null; this.tags = tags;
            observedId = id != null && id.matches("[0-9]{1,11}") ? id : null;
            observedType = type;
            this.representedWithEmptyVersion = representedWithEmptyVersion;
        }
        private boolean overlongText() { return idBytes > MAX_TEXT_BYTES || versionBytes > MAX_TEXT_BYTES; }
        public String summary() {
            return "entry_index=" + index + " missing_id=" + missingId + " missing_version=" + missingVersion +
                    " missing_type=" + missingType + " id_bytes=" + idBytes + " version_bytes=" + versionBytes +
                    " overlong_text=" + overlongText() + " observed_id=" + observedId + " observed_type=" + observedType +
                    " explicit_empty_version_observed=" + representedWithEmptyVersion + " tags=" + tags;
        }
    }

    /** Only row-local missing/empty fields and overlong ID/version fields are isolated; never guess an identity. */
    public static FaceListObservation observeFaces(List<TlvView.Part> fields) throws IOException {
        return observeFaces(fields, false);
    }

    /** Only the owner of a verified modern list reply may enable the extended-ID observation. */
    public static FaceListObservation observeFaces(List<TlvView.Part> fields, boolean verifiedModernReply) throws IOException {
        return readFaces(fields, true, false, verifiedModernReply);
    }

    /** Classic replies may be partial, but an unknown or unusable nonempty container is not an empty list. */
    public static FaceListObservation observeClassicFaces(List<TlvView.Part> fields) throws IOException {
        FaceListObservation result = readFaces(fields, true, true, false);
        if (result.faces.isEmpty() && !result.complete() && !result.hasOverlongText()) {
            throw new Core.Fault("WIRE_FACE_LIST_NO_USABLE_ROWS");
        }
        return result;
    }

    private static int bytes(TlvView.Part field) { return field == null ? -1 : field.value.length; }

    private static String observedText(TlvView.Part field) throws IOException {
        int length = bytes(field);
        // Reject the entire field, not a truncated value that could alias an installed resource.
        return length <= 0 || length > MAX_TEXT_BYTES ? null : text(field);
    }

    /** Preserve a bounded, unambiguous opaque ID, never a padded decimal ID or a guessed key. */
    private static String extendedListId(TlvView.Part field, String version, Long type, Long expand) {
        int length = bytes(field);
        if (length <= MAX_TEXT_BYTES || length > MAX_EXTENDED_LIST_ID_BYTES || version == null || type == null
                || (type & ~FacePolicy.CURRENT) != FacePolicy.EDITABLE || (expand != null && expand != 0)) return null;
        try {
            Core.resource("0", version); // Only validate the accompanying version; no ID is derived from it.
            String id = Core.utf8(field.value);
            // An exact ASCII token with a letter cannot equal a numeric resource ID after zero stripping.
            // Do not guess at the meaning of binary, padded or otherwise ambiguous values.
            return id.matches("[A-Za-z0-9._:/+=@-]+") && id.matches(".*[A-Za-z].*") ? id : null;
        } catch (IOException invalid) {
            return null; // Keep the list incomplete; never decode with replacement or trim to fit.
        }
    }

    // Shared validation of post-operation observations, distinct from command target validation.
    static boolean observedFace(TlvView.Face face) {
        return face != null && (face.extendedIdBytes != 0 || observedShortText(face.id))
                && (observedShortText(face.version) || FacePolicy.observedEmptyVersion(face)) && observedUnsignedNumber(face.type)
                && (face.expandType == null || observedUnsignedNumber(face.expandType));
    }

    private static boolean observedShortText(String text) {
        if (text == null || text.isEmpty() || text.length() > MAX_TEXT_BYTES) return false;
        byte[] value = text.getBytes(StandardCharsets.UTF_8);
        try { return value.length <= MAX_TEXT_BYTES && text.equals(Core.utf8(value)); }
        catch (IOException invalid) { return false; }
    }

    private static boolean observedUnsignedNumber(Long value) {
        return value != null && value >= 0 && value <= 0xffffffffL;
    }

    private static Long observedNumber(List<TlvView.Part> data, int tag) throws IOException {
        TlvView.Part field = unique(data, tag);
        return field == null || field.value.length == 0 ? null : number(data, tag);
    }

    private static FaceListObservation readFaces(List<TlvView.Part> fields, boolean allowIncomplete) throws IOException {
        return readFaces(fields, allowIncomplete, false, false);
    }

    private static FaceListObservation readFaces(List<TlvView.Part> fields, boolean allowIncomplete, boolean classic,
                                                 boolean verifiedModernReply) throws IOException {
        TlvView.Part root = unique(fields, 0x81);
        if (root == null) throw new Core.Fault("WIRE_FACE_LIST_ROOT_MISSING");
        Budget budget = new Budget();
        budget.initial(fields);
        List<TlvView.Part> entries = budget.decode(root.value);
        List<TlvView.Face> out = new ArrayList<TlvView.Face>();
        List<IncompleteFace> incomplete = new ArrayList<IncompleteFace>();
        int index = 0, extendedIdRows = 0, unknownEntries = 0;
        for (TlvView.Part entry : entries) {
            if (entry.tag != 0x82) {
                if (classic) throw new Core.Fault("WIRE_FACE_LIST_ENTRY_UNSUPPORTED");
                unknownEntries++;
                continue;
            }
            List<TlvView.Part> data = budget.decode(entry.value);
            TlvView.Part idField = unique(data, 3);
            String id = allowIncomplete ? observedText(idField) : text(idField);
            TlvView.Part versionField = unique(data, 4);
            String ver = allowIncomplete ? observedText(versionField) : text(versionField);
            Long type = allowIncomplete ? observedNumber(data, 5) : number(data, 5);
            Long expand = number(data, 7);
            int extendedIdBytes = 0;
            if (verifiedModernReply && id == null) {
                id = extendedListId(idField, ver, type, expand);
                if (id != null) {
                    extendedIdBytes = bytes(idField);
                    extendedIdRows++;
                }
            }
            if (id == null || ver == null || type == null) {
                if (!allowIncomplete) throw new Core.Fault("WIRE_FACE_REQUIRED_FIELD_MISSING");
                boolean emptyObserved = verifiedModernReply && bytes(versionField) == 0 && id != null
                        && id.matches("[0-9]{1,11}") && observedUnsignedNumber(type);
                incomplete.add(new IncompleteFace(index, id, bytes(idField), bytes(versionField), type, TlvView.tags(data), emptyObserved));
                if (emptyObserved) out.add(new TlvView.Face(id, "", type, expand, 0, true));
            } else {
                out.add(new TlvView.Face(id, ver, type, expand, extendedIdBytes));
            }
            index++;
        }
        return new FaceListObservation(out, incomplete, extendedIdRows, unknownEntries);
    }

    private static void validateParts(List<TlvView.Part> fields) throws IOException {
        if (fields == null) throw new Core.Fault("WIRE_FIELDS_REQUIRED");
        if (fields.size() > TlvView.MAX_FIELDS) throw new Core.Fault("WIRE_FIELDS_LIMIT");
        long bytes = 0;
        for (TlvView.Part field : fields) {
            if (field == null || field.tag < 0 || field.tag > 255 || field.value == null) {
                throw new Core.Fault("WIRE_FIELD_INVALID");
            }
            bytes += field.value.length;
            if (bytes > TlvView.MAX_BYTES) throw new Core.Fault("WIRE_FIELDS_BYTES_LIMIT");
        }
    }

    private static final class Budget {
        private int nodesLeft = MAX_TOTAL_FACE_FIELDS;
        // 只处理已知的三层；此总处理上限也限制所有解码值副本的规模。
        private int bytesLeft = TlvView.MAX_BYTES * TlvView.MAX_DEPTH;

        void initial(List<TlvView.Part> fields) throws IOException {
            takeNodes(fields.size());
            for (TlvView.Part field : fields) takeBytes(field.value.length);
        }

        List<TlvView.Part> decode(byte[] bytes) throws IOException {
            if (bytes == null || bytes.length > TlvView.MAX_BYTES) {
                throw new Core.Fault("TLV_VIEW_BYTES_LIMIT");
            }
            takeBytes(bytes.length);
            List<TlvView.Part> decoded = TlvView.decode(bytes);
            takeNodes(decoded.size());
            return decoded;
        }

        private void takeNodes(int count) throws IOException {
            if (count > nodesLeft) throw new Core.Fault("WIRE_TOTAL_FIELDS_LIMIT");
            nodesLeft -= count;
        }

        private void takeBytes(int count) throws IOException {
            if (count > bytesLeft) throw new Core.Fault("WIRE_TOTAL_BYTES_LIMIT");
            bytesLeft -= count;
        }
    }
}
