package com.empmgmt.monitoring;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Writes memory use to the log, to explain unexpected restarts. A container killed for running out
 * of memory leaves no error behind, so the last of these lines before a restart is the evidence.
 * <p>
 * Checks once a minute, logs every fifth check, and logs every check as a warning while the container
 * is near its limit. The container figure is what the host enforces (heap, metaspace, threads and
 * native memory together); it is read from the Linux cgroup files and is "n/a" elsewhere.
 */
@Component
@Slf4j
public class MemoryUsageLogger {

    private static final Path CGROUP_V2 = Path.of("/sys/fs/cgroup");
    private static final Path CGROUP_V1 = Path.of("/sys/fs/cgroup/memory");
    private static final int LOG_EVERY_CHECKS = 5;
    private static final long NEAR_LIMIT_PERCENT = 90;
    private static final long MB = 1024 * 1024;

    private int checks;

    @Scheduled(fixedRate = 60_000, initialDelay = 10_000)
    public void check() {
        try {
            long used = -1;
            long limit = -1;
            if (Files.exists(CGROUP_V2.resolve("memory.current"))) {
                used = read(CGROUP_V2.resolve("memory.current"))
                        - stat(CGROUP_V2.resolve("memory.stat"), "inactive_file");
                limit = read(CGROUP_V2.resolve("memory.max"));
            } else if (Files.exists(CGROUP_V1.resolve("memory.usage_in_bytes"))) {
                used = read(CGROUP_V1.resolve("memory.usage_in_bytes"))
                        - stat(CGROUP_V1.resolve("memory.stat"), "total_inactive_file");
                limit = read(CGROUP_V1.resolve("memory.limit_in_bytes"));
            }

            boolean nearLimit = used >= 0 && limit > 0 && used * 100 / limit >= NEAR_LIMIT_PERCENT;
            boolean routine = checks++ % LOG_EVERY_CHECKS == 0;
            if (!nearLimit && !routine) return;

            var memory = ManagementFactory.getMemoryMXBean();
            String line = String.format("MEMORY container=%s/%s heap=%dMB/%dMB nonHeap=%dMB threads=%d uptime=%dmin",
                    mb(used), mb(limit),
                    memory.getHeapMemoryUsage().getUsed() / MB,
                    memory.getHeapMemoryUsage().getMax() / MB,
                    memory.getNonHeapMemoryUsage().getUsed() / MB,
                    ManagementFactory.getThreadMXBean().getThreadCount(),
                    ManagementFactory.getRuntimeMXBean().getUptime() / 60_000);
            if (nearLimit) log.warn(line);
            else log.info(line);
        } catch (Exception e) {
            log.warn("Memory usage could not be read: {}", e.toString());
        }
    }

    /** A cgroup value in bytes; -1 for "max" (no limit). */
    private static long read(Path file) throws IOException {
        String value = Files.readString(file).trim();
        return value.equals("max") ? -1 : Long.parseLong(value);
    }

    private static long stat(Path file, String key) throws IOException {
        for (String line : Files.readAllLines(file)) {
            if (line.startsWith(key + " ")) return Long.parseLong(line.substring(key.length() + 1).trim());
        }
        return 0;
    }

    private static String mb(long bytes) {
        return bytes < 0 ? "n/a" : bytes / MB + "MB";
    }
}
