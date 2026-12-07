package com.schedule.assistant.ui.profile;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class OpenSourceLicenseRegistryTest {
    private final Path assets = Path.of("src/main/assets");

    private JsonObject registry() throws Exception {
        return JsonParser.parseString(new String(Files.readAllBytes(
                assets.resolve("open_source_licenses/registry.json")),
                StandardCharsets.UTF_8)).getAsJsonObject();
    }

    @Test public void coversEveryResolvedDebugAndReleaseRuntimeComponent() throws Exception {
        JsonObject registry = registry();
        Set<String> registered = new HashSet<>();
        for (JsonElement element : registry.getAsJsonArray("libraries")) {
            String coordinate = element.getAsJsonObject().get("coordinate").getAsString();
            assertTrue("Duplicate coordinate: " + coordinate, registered.add(coordinate));
        }
        String reportPath = System.getProperty("licenseRuntimeReport");
        assertNotNull("The Gradle verification task must supply the real runtime graph", reportPath);
        JsonObject report = JsonParser.parseString(new String(
                Files.readAllBytes(Path.of(reportPath)), StandardCharsets.UTF_8)).getAsJsonObject();
        for (String variant : new String[] {"debugRuntimeClasspath", "releaseRuntimeClasspath"}) {
            Set<String> resolved = new HashSet<>();
            for (JsonElement component : report.getAsJsonObject(variant)
                    .getAsJsonArray("components")) {
                resolved.add(component.getAsJsonObject().get("coordinate").getAsString());
            }
            assertEquals(variant + " coverage must be exact, including transitives",
                    resolved, registered);
        }
        assertTrue(registered.contains("com.github.PhilJay:MPAndroidChart:v3.1.0"));
        assertTrue(registered.contains("com.google.code.gson:gson:2.10.1"));
        assertTrue(registered.contains("com.github.kizitonwose:CalendarView:1.0.4"));
        assertTrue(registered.contains("androidx.databinding:viewbinding:9.5.3"));
        assertFalse(registered.stream().anyMatch(c -> c.contains("robolectric")
                || c.contains("room-compiler") || c.contains("gradle-plugin")));
    }

    @Test public void everyLibraryReferencesCompleteOfflineDocumentsAndProvenance() throws Exception {
        JsonObject registry = registry();
        JsonObject documents = registry.getAsJsonObject("documents");
        Set<String> referenced = new HashSet<>();
        for (JsonElement element : registry.getAsJsonArray("libraries")) {
            JsonObject library = element.getAsJsonObject();
            assertFalse(library.getAsJsonArray("licenses").isEmpty());
            assertFalse(library.getAsJsonArray("documents").isEmpty());
            assertTrue(library.get("pomUrl").getAsString().startsWith("https://"));
            assertEquals(64, library.get("pomSha256").getAsString().length());
            for (JsonElement reference : library.getAsJsonArray("documents")) {
                String identifier = reference.getAsString();
                assertTrue(identifier, documents.has(identifier));
                referenced.add(identifier);
            }
        }
        assertEquals(documents.keySet(), referenced);
        for (String identifier : referenced) {
            JsonObject document = documents.getAsJsonObject(identifier);
            Path path = assets.resolve(document.get("asset").getAsString()).normalize();
            assertTrue(path.startsWith(assets));
            byte[] data = Files.readAllBytes(path);
            assertTrue(identifier + " must contain the text, not only the license name",
                    data.length > 50);
            assertEquals(document.get("sha256").getAsString(), HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(data)));
            assertFalse(document.getAsJsonArray("sources").isEmpty());
        }
    }

    @Test public void includesMitBsdAndBoostTermsAndRealCopyrights() throws Exception {
        StringBuilder content = new StringBuilder();
        for (JsonElement element : registry().getAsJsonObject("documents").asMap().values()) {
            content.append(new String(Files.readAllBytes(assets.resolve(
                    element.getAsJsonObject().get("asset").getAsString())),
                    StandardCharsets.UTF_8));
        }
        String text = content.toString();
        assertTrue(text.contains("END OF TERMS AND CONDITIONS"));
        assertTrue(text.contains("Permission is hereby granted, free of charge"));
        assertTrue(text.contains("Kizito Nwose"));
        assertTrue(text.contains("Stephen Colebourne"));
        assertTrue(text.contains("Neither the name of JSR-310"));
        assertTrue(text.contains("Boost Software License"));
        assertTrue(text.contains("Eric Ford"));
        assertTrue(text.contains("Dhaval Patel"));
        assertTrue(text.contains("Pierre-Marc Airoldi"));
        assertTrue(text.contains("The Guava Authors"));
    }
}
