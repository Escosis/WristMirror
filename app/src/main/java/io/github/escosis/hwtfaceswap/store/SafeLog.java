package io.github.escosis.hwtfaceswap.store;

import android.content.Context;
import io.github.escosis.hwtfaceswap.protocol.TlvView;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** 有界保存脱敏通信元数据；噪音聚合只影响日志，不改变实际报文处理。 */
public final class SafeLog {
    static final int MAX_FILE = 256 * 1024, MAX_CRITICAL_ROWS = 400, MAX_TRAFFIC_ROWS = 100;
    private static final int NOISE_BATCH_PACKETS = 100;
    private static final long NOISE_WINDOW_MS = 1000;
    private final File file;
    private final LongSupplier clock;
    private final ArrayDeque<Row> critical = new ArrayDeque<>(), traffic = new ArrayDeque<>();
    private final SimpleDateFormat date = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT);
    private Consumer<List<String>> listener;
    private long sequence, lastNoisePublish, criticalEvictedRows, trafficEvictedRows;
    private boolean noisePublished, diskDirty, diskHasActive;
    private Noise activeNoise;
    private String deviceContext = "设备名称=未知 型号代码=未知 固件版本=未知";
    private String lastContext = "设备名称=未知 型号代码=未知 固件版本=未知 应用版本=未知";

    /** Retained separately from bounded rows, including after disconnect or log clearing. */
    public synchronized void deviceContext(String name, String model, String firmware) {
        String next = "设备名称=" + quotedMetadata(sanitize(name == null ? "未知" : name)) +
                " 型号代码=" + quotedMetadata(sanitize(model == null ? "未知" : model)) +
                " 固件版本=" + quotedMetadata(sanitize(firmware == null ? "未知" : firmware));
        if (next.equals(deviceContext)) return;
        deviceContext = next;
        lastContext = deviceContext;
        record("DEVICE_CONTEXT", deviceContext);
    }

    /** 上次设备信息直接取自主页记录；不参与连接判断，也不冒充当前设备。 */
    public synchronized void lastDeviceContext(String name, String model, String firmware, String appVersion) {
        lastContext = "设备名称=" + quotedMetadata(sanitize(name == null ? "未知" : name)) +
                " 型号代码=" + quotedMetadata(sanitize(model == null ? "未知" : model)) +
                " 固件版本=" + quotedMetadata(sanitize(firmware == null ? "未知" : firmware)) +
                " 应用版本=" + quotedMetadata(sanitize(appVersion == null ? "未知" : appVersion));
    }

    private static final class Row {
        final long seq;
        final String line;
        final boolean critical;
        Row(long seq, String line, boolean critical) { this.seq = seq; this.line = line; this.critical = critical; }
    }
    private static final class Counter {
        long count, bytes, first, last, encrypted, plain, metadataChanges;
        String firstMetadata = "", lastMetadata = "";
        void add(int size, long at, boolean crypted, String metadata) {
            if (count == 0) { first = at; firstMetadata = metadata; }
            else if (!lastMetadata.equals(metadata)) metadataChanges++;
            lastMetadata = metadata;
            last = at; count++; bytes += size;
            if (crypted) encrypted++; else plain++;
        }
    }
    private static final class Noise {
        final long seq, started;
        long lastSeq, count;
        final Counter rx = new Counter(), tx = new Counter();
        Noise(long seq, long started) { this.seq = seq; this.started = started; }
    }

    public SafeLog(Context c) { this(new File(c.getFilesDir(), "diagnostics")); }
    /** Package-local pure-Java seam: directory, not a device/account or external path. */
    SafeLog(File directory) { this(directory, System::currentTimeMillis); }
    SafeLog(File directory, LongSupplier clock) {
        this.clock = Objects.requireNonNull(clock);
        if (!directory.isDirectory()) directory.mkdirs();
        file = new File(directory, "connection.log");
    }
    public synchronized void setListener(Consumer<List<String>> cb) { listener = cb; publish(); }

    private static String sanitize(String s) {
        if (s == null || s.isEmpty()) return "";
        s = s.replace('\r', ' ').replace('\n', ' ');
        s = s.replaceAll("(?i)(?:[0-9a-f]{2}:){5}[0-9a-f]{2}", "<device>");
        s = s.replaceAll("(?i)(pin|secret|auth[_-]?key|huawei[_-]?id|authToken|encAuthToken)\\s*[:=]\\s*[^ ,;]+", "$1=<redacted>");
        s = s.replaceAll("(?<![0-9a-zA-Z])[0-9]{12,20}(?![0-9a-zA-Z])", "<long-number>");
        if (s.length() <= 1200) return s;
        int end = 1200;
        if (Character.isHighSurrogate(s.charAt(end - 1))) end--;
        return s.substring(0, end) + " [truncated]";
    }
    public synchronized void record(String event, String metadata) {
        sealNoise(); // Never aggregate across a control result, fault or another traffic row.
        long seq = ++sequence;
        boolean important = !"RX".equals(event) && !"TX".equals(event);
        Row row = new Row(seq, stamp(clock.getAsLong()) + " seq=" + seq + " " + sanitize(event) + " " + sanitize(metadata), important);
        add(row); persist(row); publish();
    }
    public synchronized void packet(boolean incoming, int service, int command, int bytes,
                                    List<TlvView.Part> fields, boolean encrypted) {
        packet(incoming, service, command, bytes, fields, encrypted, "");
    }
    /** Caller supplies bounded diagnostic scalars only, never packet/authentication bodies. */
    public synchronized void packet(boolean incoming, int service, int command, int bytes,
                                    List<TlvView.Part> fields, boolean encrypted, String safeMetadata) {
        String metadata = sanitize(safeMetadata);
        if ((incoming && service == 0x34 && command == 1) || (!incoming && service == 0x28 && command == 6)) {
            long at = clock.getAsLong();
            // A backwards wall clock starts a new segment; seq, not time, establishes ordering.
            if (activeNoise != null && (at < activeNoise.started || at - activeNoise.started >= NOISE_WINDOW_MS)) sealNoise();
            if (activeNoise == null) {
                while (traffic.size() >= MAX_TRAFFIC_ROWS) { traffic.removeFirst(); trafficEvictedRows++; }
                activeNoise = new Noise(sequence + 1, at);
            }
            activeNoise.lastSeq = ++sequence;
            activeNoise.count++;
            (incoming ? activeNoise.rx : activeNoise.tx).add(Math.max(0, bytes), at, encrypted, metadata);
            diskDirty = true;
            if (activeNoise.count >= NOISE_BATCH_PACKETS) { sealNoise(); publishNoise(at); }
            else if (!noisePublished || at < lastNoisePublish || at - lastNoisePublish >= NOISE_WINDOW_MS) publishNoise(at);
            return;
        }
        // Authentication/body exclusion is unchanged: only service/cmd, length and tag lengths.
        record(incoming ? "RX" : "TX", String.format(Locale.ROOT,
                "service=%02X command=%02X bytes=%d encrypted=%s tags=%s", service, command, bytes,
                encrypted, fields == null ? "raw" : TlvView.tags(fields)) + (metadata.isEmpty() ? "" : " " + metadata));
    }
    private String stamp(long at) { return date.format(new Date(at)); }
    private String counter(String name, Counter c) {
        return " " + name + "_count=" + c.count + " " + name + "_total_bytes=" + c.bytes +
                " " + name + "_first=" + (c.count == 0 ? "absent" : stamp(c.first).replace(' ', 'T')) +
                " " + name + "_last=" + (c.count == 0 ? "absent" : stamp(c.last).replace(' ', 'T')) +
                " " + name + "_encrypted=" + c.encrypted + " " + name + "_plain=" + c.plain +
                " " + name + "_metadata_changes=" + c.metadataChanges +
                " " + name + "_first_metadata=" + quotedMetadata(c.firstMetadata) +
                " " + name + "_last_metadata=" + quotedMetadata(c.lastMetadata);
    }
    private static String quotedMetadata(String metadata) {
        return metadata.isEmpty() ? "absent" : "\"" + metadata.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
    private Row noiseRow(Noise n) {
        return new Row(n.seq, stamp(n.started) + " seq=" + n.seq + " TRAFFIC_AGGREGATE last_seq=" + n.lastSeq +
                " count=" + n.count + " metadata_only=true rx_service=34 rx_command=01 tx_service=28 tx_command=06" +
                counter("rx34_01", n.rx) + counter("tx28_06", n.tx), false);
    }
    private void sealNoise() {
        if (activeNoise == null) return;
        Row row = noiseRow(activeNoise);
        activeNoise = null;
        add(row); persist(row);
    }
    private void add(Row row) {
        ArrayDeque<Row> target = row.critical ? critical : traffic;
        target.addLast(row);
        int limit = row.critical ? MAX_CRITICAL_ROWS : MAX_TRAFFIC_ROWS;
        while (target.size() > limit) {
            target.removeFirst();
            if (row.critical) criticalEvictedRows++; else trafficEvictedRows++;
        }
    }
    private List<Row> ordered() {
        List<Row> out = new ArrayList<>(critical.size() + traffic.size() + 1);
        out.addAll(critical); out.addAll(traffic);
        if (activeNoise != null) out.add(noiseRow(activeNoise));
        out.sort(Comparator.comparingLong(r -> r.seq));
        return out;
    }
    private List<String> lines() {
        List<String> out = new ArrayList<>();
        for (Row row : ordered()) out.add(row.line);
        return Collections.unmodifiableList(out);
    }
    private static byte[] encoded(Row row) { return (row.line + "\n").getBytes(StandardCharsets.UTF_8); }
    private void persist(Row row) {
        // A snapshot may have persisted a still-growing segment. Rewrite instead of appending
        // that same segment a second time. Normal rows and completed noise batches use append.
        try {
            byte[] bytes = encoded(row);
            if (diskHasActive || file.length() + bytes.length > MAX_FILE) rewriteDisk();
            else try (OutputStream out = new FileOutputStream(file, true)) { out.write(bytes); }
            diskDirty = false;
        } catch (IOException ignored) { diskDirty = true; }
    }
    private void rewriteDisk() throws IOException {
        List<Row> kept = ordered();
        long size = 0;
        for (Row row : kept) size += encoded(row).length;
        // Prefer dropping old traffic, then old critical rows. Never slice UTF-8 or a line.
        while (size > MAX_FILE && !kept.isEmpty()) {
            int remove = 0;
            for (int i = 0; i < kept.size(); i++) if (!kept.get(i).critical) { remove = i; break; }
            size -= encoded(kept.remove(remove)).length;
        }
        try (OutputStream out = new FileOutputStream(file, false)) {
            for (Row row : kept) out.write(encoded(row));
        }
        diskHasActive = activeNoise != null;
    }
    private void publishNoise(long at) {
        // Count boundaries persist batches, but do not publish 100 callbacks in one instant.
        if (!noisePublished || at < lastNoisePublish || at - lastNoisePublish >= NOISE_WINDOW_MS) {
            noisePublished = true; lastNoisePublish = at; publish();
        }
    }
    private void publish() { if (listener != null) listener.accept(lines()); }
    public synchronized String snapshot() {
        if (diskDirty) try { rewriteDisk(); diskDirty = false; } catch (IOException ignored) {}
        StringBuilder b = new StringBuilder("腕镜诊断日志（脱敏元数据，最多400关键行/100流量行，256KiB）\n");
        b.append("最近一次连接信息（不表示当前仍已连接）：").append(lastContext).append('\n');
        b.append("\n");
        for (String line : lines()) b.append(line).append('\n');
        return b.toString();
    }
    public synchronized void clear() {
        critical.clear(); traffic.clear(); activeNoise = null;
        criticalEvictedRows = trafficEvictedRows = 0;
        noisePublished = false; diskHasActive = false;
        try (OutputStream out = new FileOutputStream(file, false)) { out.write(new byte[0]); diskDirty = false; }
        catch (IOException ignored) { diskDirty = true; }
        publish();
    }
}
