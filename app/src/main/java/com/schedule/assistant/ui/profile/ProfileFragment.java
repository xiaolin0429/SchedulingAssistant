package com.schedule.assistant.ui.profile;

import android.content.Intent;
import android.net.Uri;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.Toast;
import androidx.fragment.app.Fragment;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import android.os.Bundle;
import com.schedule.assistant.R;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.entity.UserProfile;
import com.schedule.assistant.data.dao.UserProfileDao;
import android.util.Patterns;
import com.google.android.material.textfield.TextInputEditText;
import androidx.appcompat.widget.Toolbar;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.activity.result.ActivityResultLauncher;
import android.app.Activity;
import androidx.activity.OnBackPressedCallback;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Outcome;

import java.util.Objects;

public class ProfileFragment extends Fragment {
    private ImageView profileImage;
    private TextInputEditText profileName;
    private TextInputEditText profileEmail;
    private UserProfileDao userProfileDao;
    private final ActivityResultLauncher<Intent> imagePickerLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                    Uri uri = result.getData().getData();
                    if (uri != null) {
                        profileImage.setImageURI(uri);
                        profileImage.setTag(uri);
                        OperationLog.record(Action.AVATAR_SELECT, Outcome.CHANGED, OperationLog.details());
                        return;
                    }
                    // 选择器返回成功但没有带回图片：没有可选中的内容，不是用户取消。
                    OperationLog.record(Action.AVATAR_SELECT, Outcome.SKIPPED, OperationLog.details());
                    return;
                }
                OperationLog.record(Action.AVATAR_SELECT, Outcome.CANCELLED, OperationLog.details());
            });

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_profile_detail, container, false);
        profileImage = view.findViewById(R.id.profile_image);
        profileName = view.findViewById(R.id.profile_name);
        profileEmail = view.findViewById(R.id.profile_email);
        Button saveButton = view.findViewById(R.id.save_button);

        AppDatabase db = AppDatabase.getDatabase(getActivity());
        userProfileDao = db.userProfileDao();

        loadProfileInfo();

        profileImage.setOnClickListener(v -> openImageChooser());
        saveButton.setOnClickListener(v -> saveProfileInfo());

        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        Toolbar toolbar = view.findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> requireActivity().getOnBackPressedDispatcher().onBackPressed());

        requireActivity().getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(),
                new OnBackPressedCallback(true) {
                    @Override
                    public void handleOnBackPressed() {
                        if (isEnabled()) {
                            setEnabled(false);
                            requireActivity().getOnBackPressedDispatcher().onBackPressed();
                        }
                    }
                });
    }

    private void loadProfileInfo() {
        new Thread(() -> {
            UserProfile userProfile = userProfileDao.getUserProfile();
            if (userProfile != null) {
                requireActivity().runOnUiThread(() -> {
                    profileName.setText(userProfile.getName());
                    profileEmail.setText(userProfile.getEmail());
                    if (userProfile.getImageUri() != null) {
                        Uri imageUri = Uri.parse(userProfile.getImageUri());
                        profileImage.setImageURI(imageUri);
                    }
                });
            }
        }).start();
    }

    private void openImageChooser() {
        OperationLog.record(Action.AVATAR_SELECT, Outcome.STARTED, OperationLog.details());
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("image/*");
        imagePickerLauncher.launch(Intent.createChooser(intent, "Select Picture"));
    }

    private void saveProfileInfo() {
        String name = Objects.requireNonNull(profileName.getText()).toString().trim();
        String email = Objects.requireNonNull(profileEmail.getText()).toString().trim();

        if (!email.isEmpty() && !Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            OperationLog.record(Action.PROFILE_SAVE, Outcome.BLOCKED,
                    OperationLog.details().put("reason", "INVALID_INPUT"));
            Toast.makeText(getActivity(), getString(R.string.invalid_email_format), Toast.LENGTH_SHORT).show();
            return;
        }

        Uri imageUri = (Uri) profileImage.getTag();
        String imageUriString = imageUri != null ? imageUri.toString() : "";

        if (getActivity() == null) {
            return;
        }

        OperationLog.Operation operation = OperationLog.begin(Action.PROFILE_SAVE);
        new Thread(() -> {
            try {
                UserProfile userProfile = userProfileDao.getUserProfile();
                // 只记录哪些字段发生变化，不记录字段内容。
                String previousName = userProfile == null ? "" : userProfile.getName();
                String previousEmail = userProfile == null ? "" : userProfile.getEmail();
                String previousAvatar = userProfile == null ? "" : userProfile.getImageUri();
                if (userProfile == null) {
                    userProfile = new UserProfile();
                    userProfile.setName(name);
                    userProfile.setImageUri(imageUriString);
                    userProfile.setEmail(email);
                    userProfileDao.insert(userProfile);
                } else {
                    userProfileDao.updateProfile(userProfile.getId(), name, imageUriString, email);
                }
                operation.success(OperationLog.details()
                        .put("name_changed", !Objects.equals(previousName, name))
                        .put("email_changed", !Objects.equals(previousEmail, email))
                        .put("avatar_changed", !Objects.equals(previousAvatar, imageUriString)));

                if (getActivity() != null) {
                    getActivity().runOnUiThread(() -> Toast
                            .makeText(getActivity(), getString(R.string.profile_saved), Toast.LENGTH_SHORT).show());
                }
            } catch (RuntimeException e) {
                // 记录实际结果后按原样向外抛出。
                operation.fail(e);
                throw e;
            }
        }).start();
    }
}