package com.schedule.assistant.ui.profile;

import android.content.res.AssetManager;
import android.content.res.Resources;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.navigation.Navigation;
import com.schedule.assistant.R;
import com.schedule.assistant.databinding.FragmentOpenSourceLicenseBinding;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 开源许可页面Fragment
 * 显示应用使用的开源库及其许可证信息
 */
public class OpenSourceLicenseFragment extends Fragment {
    private FragmentOpenSourceLicenseBinding binding;
    private final Handler licenseHandler = new Handler(Looper.getMainLooper());
    private ExecutorService licenseExecutor;
    private Future<?> licenseLoad;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        binding = FragmentOpenSourceLicenseBinding.inflate(inflater, container, false);
        setupToolbar();
        return binding.getRoot();
    }

    private void setupToolbar() {
        Toolbar toolbar = binding.toolbar;
        AppCompatActivity activity = (AppCompatActivity) requireActivity();
        activity.setSupportActionBar(toolbar);
        if (activity.getSupportActionBar() != null) {
            activity.getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            activity.getSupportActionBar().setDisplayShowHomeEnabled(true);
            activity.getSupportActionBar().setTitle(R.string.open_source_licenses);
        }
        toolbar.setNavigationOnClickListener(v -> Navigation.findNavController(v).navigateUp());
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        setupLicenseList();
    }

    private void setupLicenseList() {
        FragmentOpenSourceLicenseBinding target = binding;
        AssetManager assets = requireContext().getApplicationContext().getAssets();
        Resources resources = target.getRoot().getResources();
        String error = resources.getString(R.string.license_load_error);
        target.licenseContent.setText(R.string.license_loading);
        licenseExecutor = Executors.newSingleThreadExecutor();
        licenseLoad = licenseExecutor.submit(() -> {
            String content;
            try {
                content = readLicenses(assets, resources);
            } catch (IOException | JsonParseException e) {
                if (Thread.currentThread().isInterrupted()) return;
                Log.e("OpenSourceLicenses", "Unable to load bundled license notices", e);
                content = error;
            }
            if (Thread.currentThread().isInterrupted()) return;
            String loaded = content;
            licenseHandler.post(() -> {
                // A destroyed view must not update a newly created binding.
                if (binding == target) target.licenseContent.setText(loaded);
            });
        });
        licenseExecutor.shutdown();
    }

    protected String readLicenses(AssetManager assets, Resources resources) throws IOException {
        return loadLicenseText(assets, resources);
    }

    static String loadLicenseText(AssetManager assets) throws IOException {
        return loadLicenseText(assets, null);
    }

    private static String label(Resources resources, int identifier) {
        return resources == null ? "" : resources.getString(identifier);
    }

    private static String loadLicenseText(AssetManager assets, Resources resources) throws IOException {
        JsonObject registry = JsonParser.parseString(readAsset(
                assets, "open_source_licenses/registry.json")).getAsJsonObject();
        JsonObject documents = registry.getAsJsonObject("documents");
        StringBuilder text = new StringBuilder(label(resources, R.string.license_intro))
                .append("\n\n");
        Map<String, Integer> referenced = new LinkedHashMap<>();
        Map<Integer, List<JsonObject>> groups = new LinkedHashMap<>();
        for (JsonElement element : registry.getAsJsonArray("libraries")) {
            JsonObject library = element.getAsJsonObject();
            String coordinate = library.get("coordinate").getAsString();
            int group = "metadata".equals(library.get("scope").getAsString())
                    ? R.string.license_group_metadata : coordinate.startsWith("androidx.")
                    ? R.string.license_group_androidx : coordinate.startsWith("com.google.")
                    ? R.string.license_group_google : coordinate.startsWith("org.jetbrains.kotlin")
                    ? R.string.license_group_kotlin : R.string.license_group_other;
            groups.computeIfAbsent(group, key -> new ArrayList<>()).add(library);
        }
        for (Map.Entry<Integer, List<JsonObject>> group : groups.entrySet()) {
            text.append(label(resources, group.getKey())).append("\n\n");
            for (JsonObject library : group.getValue()) {
                text.append(library.get("name").getAsString()).append('\n')
                        .append(library.get("coordinate").getAsString()).append('\n');
                if ("metadata".equals(library.get("scope").getAsString())) {
                    text.append(label(resources, R.string.license_metadata_note)).append('\n');
                }
                text.append(label(resources, R.string.license_label)).append(' ');
                for (JsonElement license : library.getAsJsonArray("licenses")) {
                    text.append(license.getAsString()).append(' ');
                }
                text.append('\n').append(label(resources, R.string.license_notices_label)).append(' ');
                for (JsonElement reference : library.getAsJsonArray("documents")) {
                    String identifier = reference.getAsString();
                    int number = referenced.computeIfAbsent(identifier, key -> referenced.size() + 1);
                    text.append('[').append(number).append("] ");
                }
                text.append("\n\n");
            }
        }
        text.append(label(resources, R.string.license_full_text_heading)).append("\n\n");
        for (String identifier : referenced.keySet()) {
            JsonObject document = documents.getAsJsonObject(identifier);
            text.append('[').append(referenced.get(identifier)).append("] ")
                    .append(document.get("title").getAsString()).append("\n\n")
                    .append(readAsset(assets, document.get("asset").getAsString()))
                    .append("\n\n");
        }
        return text.toString();
    }

    private static String readAsset(AssetManager assets, String path) throws IOException {
        try (Reader reader = new InputStreamReader(assets.open(path), StandardCharsets.UTF_8)) {
            StringBuilder text = new StringBuilder();
            char[] buffer = new char[4096];
            int count;
            while ((count = reader.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                text.append(buffer, 0, count);
            }
            return text.toString();
        }
    }

    @Override
    public void onDestroyView() {
        if (licenseLoad != null) licenseLoad.cancel(true);
        if (licenseExecutor != null) licenseExecutor.shutdownNow();
        licenseHandler.removeCallbacksAndMessages(null);
        super.onDestroyView();
        binding = null;
    }
}
