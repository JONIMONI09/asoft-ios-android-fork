package com.asoft.ios;

import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LogHtmlExporterTest {
    @Test
    public void sanitizeAndRecoverHandlesNormalPartialAndAllNulLogs() {
        String normal = "2026-11-30 17:22:01 launchd: ok\n";
        assertEquals(normal, RunLogs.sanitizeAndRecover(normal, normal.length()));

        // Partially zero-filled F2FS log: recovers readable lines
        StringBuilder partial = new StringBuilder();
        for (int i = 0; i < 4096; i++) partial.append('\0');
        partial.append("17:22:05 vkAllocHost ptr=0x1000 vmas=2\n17:22:06 panic: kgsl fault\n");
        String rec = RunLogs.sanitizeAndRecover(partial.toString(), partial.length());
        assertTrue(rec.contains("[Recovered log:"));
        assertTrue(rec.contains("vkAllocHost"));
        assertTrue(rec.contains("panic: kgsl fault"));
        assertEquals(-1, rec.indexOf('\0'));

        // 100% zero-filled 42 KB F2FS file (like Screenshot_20261130_201039.jpg)
        char[] zeros = new char[42000];
        String damaged = RunLogs.sanitizeAndRecover(new String(zeros), 42000L);
        assertTrue(damaged.contains("[Damaged log: 42 KB"));
        assertTrue(damaged.contains("F2FS"));
        assertEquals(-1, damaged.indexOf('\0'));
    }

    @Test
    public void buildHtmlEscapesScriptBreakoutAndIncludesStatsAndCharts() {
        LogHtmlExporter.LogEntry e1 = new LogHtmlExporter.LogEntry(
                "console", "iOS console", "System", "serial.txt", 1234, "2026-11-30 17:22:01",
                "17:22:01 boot ok\n17:22:02 </script><script>alert(1)</script> fatal panic\n17:22:03 warn: slow\n");
        LogHtmlExporter.ReportData data = new LogHtmlExporter.ReportData(
                "2026-11-30 17:25:00",
                "0.1.7-advanced-38",
                "nubia NP03J",
                "Android 16 (API 36)",
                "Adreno 750 Turnip",
                "4 active",
                "vcpus=auto",
                Collections.singletonList(e1));

        assertEquals(3, e1.lineCount);
        assertEquals(1, e1.errorCount);
        assertEquals(1, e1.warnCount);

        String html = LogHtmlExporter.buildHtml(data);
        assertTrue(html.startsWith("<!DOCTYPE html>"));
        assertTrue(html.contains("ASoftware Diagnostic Dossier"));
        assertTrue(html.contains("nubia NP03J"));
        assertTrue(html.contains("sevChart"));
        assertTrue(html.contains("tlChart"));
        assertTrue(html.contains("createTextNode"));
        assertTrue(html.contains("btnDlTxt"));
        assertTrue(html.contains("btnFirstErr"));
        // Verify raw </script> from log text was escaped to \u003c/script\u003e
        assertFalse(html.contains("</script><script>alert(1)</script>"));
        assertTrue(html.contains("\\u003c/script\\u003e"));
    }

    @Test
    public void repairFileIfDamagedResetsAllNulAndRecoversPartialFiles() throws Exception {
        java.io.File allNul = java.io.File.createTempFile("asoft-allnul-", ".txt");
        java.io.File partial = java.io.File.createTempFile("asoft-partial-", ".txt");
        try {
            // 1. 42 KB all-NUL file -> reset to 0 bytes so fresh logs write cleanly
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(allNul)) {
                fos.write(new byte[42_000]);
            }
            assertTrue(RunLogs.hasNulBytes(allNul));
            assertTrue(RunLogs.repairFileIfDamaged(allNul));
            assertEquals(0L, allNul.length());
            assertFalse(RunLogs.hasNulBytes(allNul));

            // 2. Partial NUL file -> rewritten cleanly with surviving text and 0 NULs
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(partial)) {
                fos.write(new byte[4096]);
                fos.write("17:22:01 surviving line\n".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
            }
            assertTrue(RunLogs.hasNulBytes(partial));
            assertTrue(RunLogs.repairFileIfDamaged(partial));
            assertFalse(RunLogs.hasNulBytes(partial));
            String after = RunLogs.tail(partial, 4096, java.nio.charset.StandardCharsets.ISO_8859_1);
            assertTrue(after.contains("17:22:01 surviving line"));
            assertFalse(after.contains("[Recovered log:"));
        } finally {
            allNul.delete();
            partial.delete();
        }
    }

    @Test
    public void repairFileIfDamagedCleansDamagedPlaceholderAndAvoidsMojibake() throws Exception {
        String damagedMsg = RunLogs.sanitizeAndRecover(new String(new byte[4096]), 42_000L);
        assertFalse("Damaged notice must not contain non-ASCII em-dash", damagedMsg.contains("\u2014"));
        assertTrue(damagedMsg.startsWith("[Damaged log:"));

        java.io.File ph = java.io.File.createTempFile("asoft-placeholder-", ".txt");
        try {
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(ph)) {
                fos.write(damagedMsg.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            assertTrue(RunLogs.isDamagedPlaceholder(ph));
            assertTrue(RunLogs.repairFileIfDamaged(ph));
            assertEquals(0L, ph.length());
            assertFalse(RunLogs.isDamagedPlaceholder(ph));
        } finally {
            ph.delete();
        }
    }
}
