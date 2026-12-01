package com.asoft.ios;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.Properties;

import org.junit.Test;

public class SettingsStoreTest {
    @Test
    public void saveAndLoadPropertiesRoundTripsAtomically() throws Exception {
        File dir = Files.createTempDirectory("settings-store-test").toFile();
        try {
            File target = new File(dir, "asoft-settings.properties");
            Properties out = new Properties();
            out.setProperty("compat.disable_all_logging", "true");
            out.setProperty("compat.kgsl_trace", "true");
            out.setProperty("perf.vcpus", "6");
            out.setProperty("update.fork_channel", "true");
            out.setProperty("asoft.auto-crash-issue", "false");

            SettingsStore.saveToFile(target, out);

            assertTrue(target.isFile());
            assertFalse(new File(dir, "asoft-settings.properties.tmp").exists());

            Properties in = SettingsStore.loadFromFile(target);
            assertEquals("true", in.getProperty("compat.disable_all_logging"));
            assertEquals("true", in.getProperty("compat.kgsl_trace"));
            assertEquals("6", in.getProperty("perf.vcpus"));
            assertEquals("true", in.getProperty("update.fork_channel"));
            assertEquals("false", in.getProperty("asoft.auto-crash-issue"));
        } finally {
            for (File f : dir.listFiles()) {
                f.delete();
            }
            dir.delete();
        }
    }
}
