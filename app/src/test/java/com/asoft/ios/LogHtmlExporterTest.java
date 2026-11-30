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
        // Verify raw </script> from log text was escaped to \u003c/script\u003e
        assertFalse(html.contains("</script><script>alert(1)</script>"));
        assertTrue(html.contains("\\u003c/script\\u003e"));
    }
}
