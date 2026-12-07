package com.schedule.assistant.ui.profile;

import android.app.Application;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.os.Looper;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.schedule.assistant.R;
import java.io.InputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.android.controller.ActivityController;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class, qualifiers = "zh-w320dp-h480dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public class OpenSourceLicenseUiTest {
    private ActivityController<AppCompatActivity> controller;
    private OpenSourceLicenseFragment fragment;

    @Before public void setup() throws Exception {
        controller = Robolectric.buildActivity(AppCompatActivity.class);
        controller.get().setTheme(R.style.Theme_App);
        controller.setup();
        fragment = new OpenSourceLicenseFragment();
        controller.get().getSupportFragmentManager().beginTransaction()
                .add(android.R.id.content, fragment, "licenses").commitNow();
        awaitLoad();
    }

    @After public void teardown() {
        if (controller != null) controller.pause().stop().destroy();
    }

    private String content() {
        TextView view = fragment.requireView().findViewById(R.id.license_content);
        return view.getText().toString();
    }

    private Object field(String name) throws Exception {
        Field field = OpenSourceLicenseFragment.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(fragment);
    }

    private void awaitLoad() throws Exception {
        ((Future<?>) field("licenseLoad")).get(20, TimeUnit.SECONDS);
        shadowOf(Looper.getMainLooper()).idle();
    }

    private void replace(OpenSourceLicenseFragment replacement) {
        controller.get().getSupportFragmentManager().beginTransaction().remove(fragment).commitNow();
        fragment = replacement;
        controller.get().getSupportFragmentManager().beginTransaction()
                .add(android.R.id.content, fragment, "licenses").commitNow();
    }

    private String asset(String path) throws Exception {
        AssetManager assets = controller.get().getAssets();
        try (InputStream input = assets.open(path)) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test public void originalCardLoadsEveryRegistryCoordinateOffline() throws Exception {
        JsonObject registry = JsonParser.parseString(
                asset("open_source_licenses/registry.json")).getAsJsonObject();
        String text = content();
        for (JsonElement entry : registry.getAsJsonArray("libraries")) {
            assertTrue(entry.toString(), text.contains(
                    entry.getAsJsonObject().get("coordinate").getAsString()));
        }
        assertNotNull(fragment.requireView().findViewById(R.id.toolbar));
        assertNotNull(fragment.requireView().findViewById(R.id.license_title));
    }

    @Test public void pageDisplaysEveryCompleteDocumentWithoutNetwork() throws Exception {
        JsonObject documents = JsonParser.parseString(
                asset("open_source_licenses/registry.json")).getAsJsonObject()
                .getAsJsonObject("documents");
        String text = content();
        for (JsonElement entry : documents.asMap().values()) {
            String path = entry.getAsJsonObject().get("asset").getAsString();
            assertTrue(path, text.contains(asset(path)));
        }
    }

    @Test public void destroyingAndRecreatingTheViewReloadsTheSameLicenses() throws Exception {
        String initial = content();
        controller.get().getSupportFragmentManager().beginTransaction()
                .detach(fragment).commitNow();
        assertNull(fragment.getView());
        controller.get().getSupportFragmentManager().beginTransaction()
                .attach(fragment).commitNow();
        awaitLoad();
        assertEquals(initial, content());
    }

    public static class BackgroundLicenseFragment extends OpenSourceLicenseFragment {
        volatile boolean background;
        @Override protected String readLicenses(AssetManager assets, Resources resources) {
            background = Looper.myLooper() != Looper.getMainLooper();
            return "Background license text";
        }
    }

    @Test public void readingRunsOffTheMainThread() throws Exception {
        BackgroundLicenseFragment background = new BackgroundLicenseFragment();
        replace(background);
        awaitLoad();
        assertTrue(background.background);
        assertEquals("Background license text", content());
    }

    public static class BlockingLicenseFragment extends OpenSourceLicenseFragment {
        final AtomicInteger calls = new AtomicInteger();
        final CountDownLatch firstStarted = new CountDownLatch(1);
        final CountDownLatch secondStarted = new CountDownLatch(1);
        final CountDownLatch releaseFirst = new CountDownLatch(1);
        final CountDownLatch releaseSecond = new CountDownLatch(1);

        @Override protected String readLicenses(AssetManager assets, Resources resources) {
            int call = calls.incrementAndGet();
            (call == 1 ? firstStarted : secondStarted).countDown();
            CountDownLatch release = call == 1 ? releaseFirst : releaseSecond;
            // Simulate an I/O operation that finishes despite cancellation.
            boolean done = false;
            while (!done) {
                try {
                    release.await();
                    done = true;
                } catch (InterruptedException ignored) {
                }
            }
            Thread.interrupted();
            return call == 1 ? "Old view license text" : "New view license text";
        }
    }

    @Test public void callbackFromDestroyedViewCannotOverwriteNewBinding() throws Exception {
        BlockingLicenseFragment blocked = new BlockingLicenseFragment();
        try {
            replace(blocked);
            assertTrue(blocked.firstStarted.await(20, TimeUnit.SECONDS));
            ExecutorService oldExecutor = (ExecutorService) field("licenseExecutor");
            controller.get().getSupportFragmentManager().beginTransaction()
                    .detach(fragment).commitNow();
            controller.get().getSupportFragmentManager().beginTransaction()
                    .attach(fragment).commitNow();
            assertTrue(blocked.secondStarted.await(20, TimeUnit.SECONDS));
            blocked.releaseFirst.countDown();
            assertTrue(oldExecutor.awaitTermination(20, TimeUnit.SECONDS));
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(controller.get().getString(R.string.license_loading), content());
            blocked.releaseSecond.countDown();
            awaitLoad();
            assertEquals("New view license text", content());
        } finally {
            blocked.releaseFirst.countDown();
            blocked.releaseSecond.countDown();
        }
    }

    @Test @Config(qualifiers = "en-w320dp-h480dp-mdpi")
    public void defaultLanguageUsesEnglishResources() {
        assertTrue(content().startsWith(controller.get().getString(R.string.license_intro)));
        assertTrue(content().contains("Full Licenses and Copyright Notices"));
        assertFalse(content().contains("许可："));
    }

    public static class FailingLicenseFragment extends OpenSourceLicenseFragment {
        @Override protected String readLicenses(AssetManager assets, Resources resources)
                throws IOException {
            throw new IOException("Synthetic missing asset");
        }
    }

    @Test public void assetReadFailureUsesLocalizedError() throws Exception {
        replace(new FailingLicenseFragment());
        awaitLoad();
        assertEquals(controller.get().getString(R.string.license_load_error), content());
    }
}
