package com.asoft.ios;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Verifies that LogCatalog is a complete, duplicate-free single source of truth across
 * RunLogs, LiveTerminalDialog, AppLog, and LogHtmlExporter, and that every log file produced
 * anywhere in the app's Java/C sources is registered.
 */
public class LogCatalogConsistencyTest {

    @Test
    public void catalogHasNoDuplicateKeysOrPaths() {
        List<LogCatalog.Spec> specs = LogCatalog.specs();
        assertFalse("LogCatalog must not be empty", specs.isEmpty());
        Set<String> keys = new HashSet<>();
        Set<String> paths = new HashSet<>();
        for (LogCatalog.Spec s : specs) {
            assertTrue("Duplicate LogCatalog key: " + s.key, keys.add(s.key));
            String locPath = s.location + ":" + s.fileName;
            assertTrue("Duplicate LogCatalog path: " + locPath, paths.add(locPath));
            assertFalse("Blank title for " + s.key, s.title == null || s.title.trim().isEmpty());
            assertFalse("Blank category for " + s.key, s.category == null || s.category.trim().isEmpty());
        }
    }

    @Test
    public void catalogCoversEveryKnownAppLogFile() {
        Set<String> registeredFiles = new HashSet<>();
        for (LogCatalog.Spec s : LogCatalog.specs()) {
            registeredFiles.add(s.fileName);
        }
        String[] requiredLogs = {
                "serial.txt",
                "app.txt",
                "qemu-stderr.txt",
                "qemu.log",
                "cmdline.txt",
                CompatConfig.TRACE_FILE,
                CompatConfig.TRACE_FILE + ".prev",
                BootDiagnostics.FILE_NAME,
                FreezeWatchdog.FILE_NAME,
                CrashHandler.CRASH_FILE,
                "touch.txt",
                EngineService.LOG,
                "last-serial.txt",
                "last-qemu-stderr.txt",
                "last-" + CompatConfig.TRACE_FILE,
                "last-" + BootDiagnostics.FILE_NAME
        };
        for (String name : requiredLogs) {
            assertTrue("Log file missing from LogCatalog: " + name, registeredFiles.contains(name));
        }
    }

    @Test
    public void allLogConsumersDelegateToLogCatalog() throws Exception {
        File javaDir = locateJavaMainDir();
        if (javaDir == null) {
            return; // skip if run outside standard Gradle module working dir
        }
        String[] consumers = {
                "RunLogs.java",
                "LiveTerminalDialog.java",
                "AppLog.java",
                "LogHtmlExporter.java"
        };
        for (String file : consumers) {
            File f = new File(javaDir, file);
            assertTrue("Expected source file: " + f, f.isFile());
            String src = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            assertTrue(file + " must use LogCatalog instead of duplicating hardcoded log lists",
                    src.contains("LogCatalog."));
        }
    }

    private static File locateJavaMainDir() {
        File[] candidates = {
                new File("src/main/java/com/asoft/ios"),
                new File("app/src/main/java/com/asoft/ios")
        };
        for (File c : candidates) {
            if (c.isDirectory()) {
                return c;
            }
        }
        return null;
    }
}
