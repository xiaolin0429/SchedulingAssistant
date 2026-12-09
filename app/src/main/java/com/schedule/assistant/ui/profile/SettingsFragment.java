package com.schedule.assistant.ui.profile;

import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.Toolbar;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.Navigation;
import androidx.navigation.fragment.NavHostFragment;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleEventObserver;
import androidx.lifecycle.SavedStateHandle;
import com.google.android.material.switchmaterial.SwitchMaterial;
import com.google.android.material.slider.Slider;
import com.google.android.material.radiobutton.MaterialRadioButton;
import com.schedule.assistant.R;
import com.schedule.assistant.SchedulingAssistantApp;
import com.schedule.assistant.data.AppDatabase;
import com.schedule.assistant.data.dao.UserSettingsDao;
import com.schedule.assistant.data.entity.UserSettings;
import com.schedule.assistant.logging.OperationLog;
import com.schedule.assistant.logging.OperationLog.Action;
import com.schedule.assistant.logging.OperationLog.Outcome;
import com.schedule.assistant.util.DateFontScale;
import com.schedule.assistant.service.NotificationService;

/**
 * 设置页面Fragment
 * 用于管理用户设置，包括主题、语言、通知等
 */
public class SettingsFragment extends Fragment {
    private static final String TAG = "SettingsFragment";
    private static final String KEY_SHOULD_POP_BACK = "should_pop_back";
    private UserSettingsDao userSettingsDao;
    private SettingsViewModel viewModel;
    private SwitchMaterial notificationSwitch;
    private Slider notificationTimeSlider;
    private MaterialRadioButton themeSystemRadio;
    private MaterialRadioButton themeLightRadio;
    private MaterialRadioButton themeDarkRadio;
    private MaterialRadioButton languageSystemRadio;
    private MaterialRadioButton languageChineseRadio;
    private MaterialRadioButton languageEnglishRadio;
    private MaterialRadioButton dateFontSmallRadio;
    private MaterialRadioButton dateFontStandardRadio;
    private MaterialRadioButton dateFontLargeRadio;
    private MaterialRadioButton dateFontExtraLargeRadio;
    private TextView dateFontPreview;
    private SavedStateHandle savedStateHandle;
    private SwitchMaterial syncSystemAlarmSwitch;
    /** 正在把已保存的设置回显到控件；此时触发的监听不是用户操作。 */
    private boolean restoringSettings;
    private final ActivityResultLauncher<String> notificationPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                OperationLog.Details permission = OperationLog.details()
                        .put("permission", "NOTIFICATION").put("enabled", granted);
                OperationLog.record(Action.PERMISSION_RESULT, granted ? Outcome.SUCCESS : Outcome.BLOCKED,
                        granted ? permission : permission.put("reason", "PERMISSION_DENIED"));
                if (notificationSwitch != null && getView() != null) {
                    notificationSwitch.setChecked(granted);
                    notificationTimeSlider.setEnabled(granted);
                }
                // 开关回到权限结果对应的状态时已经记录过这一次写入，这里不重复记录。
                saveNotificationSettings(granted, null);
            });

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        savedStateHandle = new SavedStateHandle();
        viewModel = new ViewModelProvider(this).get(SettingsViewModel.class);

        // 添加生命周期观察者来处理Fragment状态变化
        getLifecycle().addObserver((LifecycleEventObserver) (source, event) -> {
            if (event == Lifecycle.Event.ON_STOP) {
                // 在Fragment停止时检查是否需要清理导航栈
                if (isBottomNavigation() && isAdded() && !requireActivity().isChangingConfigurations()) {
                    savedStateHandle.set(KEY_SHOULD_POP_BACK, true);
                }
            } else if (event == Lifecycle.Event.ON_RESUME) {
                // 在Fragment恢复时检查是否需要返回
                if (savedStateHandle.contains(KEY_SHOULD_POP_BACK) &&
                        savedStateHandle.get(KEY_SHOULD_POP_BACK) == Boolean.TRUE) {
                    savedStateHandle.remove(KEY_SHOULD_POP_BACK);
                    NavHostFragment.findNavController(this)
                            .popBackStack(R.id.profileMainFragment, false);
                }
            }
        });
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_settings, container, false);

        // 初始化数据库
        AppDatabase db = AppDatabase.getDatabase(requireContext());
        userSettingsDao = db.userSettingsDao();

        // 初始化视图
        initializeViews(view);
        // 设置监听器
        setupListeners();
        // 加载设置
        loadSettings();

        // 设置返回键处理
        requireActivity().getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(),
                new OnBackPressedCallback(true) {
                    @Override
                    public void handleOnBackPressed() {
                        Navigation.findNavController(requireView()).navigateUp();
                    }
                });

        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        // 初始化视图
        notificationSwitch = view.findViewById(R.id.notificationSwitch);
        notificationTimeSlider = view.findViewById(R.id.notificationTimeSlider);
        TextView notificationTimeText = view.findViewById(R.id.notificationTimeText);

        // 设置滑动条监听器
        notificationTimeSlider.addOnChangeListener((slider, value, fromUser) -> {
            int minutes = (int) value;
            notificationTimeText.setText(getString(R.string.notification_time_format, minutes));
            if (fromUser) {
                // 同一次调整会依次通知两处已注册的监听，日志只由第一处创建的操作记录。
                saveNotificationTime(minutes, null);
            }
        });

        // 加载用户设置
        viewModel.getUserSettings().observe(getViewLifecycleOwner(), settings -> {
            if (settings != null) {
                reflectSettings(() -> {
                    notificationSwitch.setChecked(settings.isNotificationEnabled());
                    notificationTimeSlider.setValue(settings.getNotificationAdvanceTime());
                    notificationTimeText.setText(getString(R.string.notification_time_format,
                            settings.getNotificationAdvanceTime()));
                });
            }
        });

        ((SchedulingAssistantApp) requireActivity().getApplication())
                .getDateFontSizeLiveData().observe(getViewLifecycleOwner(), size -> {
                    int index = DateFontScale.clamp(size);
                    checkDateFontRadio(index);
                    applyDateFontPreview(index);
                });
    }

    /**
     * 检查是否是通过底部导航栏切换
     */
    private boolean isBottomNavigation() {
        if (!isAdded())
            return false;
        View navView = requireActivity().findViewById(R.id.nav_view);
        return navView != null && navView.getVisibility() == View.VISIBLE;
    }

    /**
     * 初始化视图组件
     * 
     * @param view 根视图
     */
    private void initializeViews(View view) {
        // 初始化Toolbar
        Toolbar toolbar = view.findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> Navigation.findNavController(v).navigateUp());

        // 初始化通知设置
        notificationSwitch = view.findViewById(R.id.notificationSwitch);
        notificationTimeSlider = view.findViewById(R.id.notificationTimeSlider);
        syncSystemAlarmSwitch = view.findViewById(R.id.syncSystemAlarmSwitch);

        // 初始化主题设置
        themeSystemRadio = view.findViewById(R.id.theme_system);
        themeLightRadio = view.findViewById(R.id.theme_light);
        themeDarkRadio = view.findViewById(R.id.theme_dark);

        // 初始化语言设置
        languageSystemRadio = view.findViewById(R.id.language_system);
        languageChineseRadio = view.findViewById(R.id.language_chinese);
        languageEnglishRadio = view.findViewById(R.id.language_english);

        // 初始化日期字号设置
        dateFontSmallRadio = view.findViewById(R.id.date_font_small);
        dateFontStandardRadio = view.findViewById(R.id.date_font_standard);
        dateFontLargeRadio = view.findViewById(R.id.date_font_large);
        dateFontExtraLargeRadio = view.findViewById(R.id.date_font_extra_large);
        dateFontPreview = view.findViewById(R.id.date_font_preview);
        applyDateFontPreview(DateFontScale.DEFAULT);
    }

    /**
     * 设置监听器
     */
    private void setupListeners() {
        // 通知开关监听器
        notificationSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            saveNotificationSettings(isChecked, restoringSettings ? null
                    : OperationLog.begin(Action.SETTING_CHANGE, OperationLog.details()
                            .put("setting", "NOTIFICATION").put("enabled", isChecked)));
            notificationTimeSlider.setEnabled(isChecked);
        });
        notificationSwitch.setOnClickListener(view -> {
            if (notificationSwitch.isChecked()) requestNotificationPermission();
        });

        // 系统闹钟同步开关监听器
        syncSystemAlarmSwitch
                .setOnCheckedChangeListener((buttonView, isChecked) -> saveSyncSystemAlarmSettings(isChecked,
                        restoringSettings ? null
                                : OperationLog.begin(Action.SETTING_CHANGE, OperationLog.details()
                                        .put("setting", "SYSTEM_ALARM").put("enabled", isChecked))));

        // 通知时间滑块监听器
        notificationTimeSlider.addOnChangeListener((slider, value, fromUser) -> {
            if (fromUser) {
                saveNotificationTime((int) value);
            }
        });

        // 主题设置监听器
        View.OnClickListener themeListener = v -> {
            int themeMode = 0;
            if (v.getId() == R.id.theme_light) {
                themeMode = 1;
            } else if (v.getId() == R.id.theme_dark) {
                themeMode = 2;
            }
            saveThemeSettings(themeMode);
        };

        themeSystemRadio.setOnClickListener(themeListener);
        themeLightRadio.setOnClickListener(themeListener);
        themeDarkRadio.setOnClickListener(themeListener);

        // 语言设置监听器
        View.OnClickListener languageListener = v -> {
            int languageMode = 0;
            if (v.getId() == R.id.language_chinese) {
                languageMode = 1;
            } else if (v.getId() == R.id.language_english) {
                languageMode = 2;
            }
            saveLanguageSettings(languageMode);
        };

        languageSystemRadio.setOnClickListener(languageListener);
        languageChineseRadio.setOnClickListener(languageListener);
        languageEnglishRadio.setOnClickListener(languageListener);

        // 日期字号监听器
        View.OnClickListener dateFontListener = v -> {
            int size = DateFontScale.STANDARD;
            if (v.getId() == R.id.date_font_small) {
                size = DateFontScale.SMALL;
            } else if (v.getId() == R.id.date_font_large) {
                size = DateFontScale.LARGE;
            } else if (v.getId() == R.id.date_font_extra_large) {
                size = DateFontScale.EXTRA_LARGE;
            }
            saveDateFontSize(size);
        };
        dateFontSmallRadio.setOnClickListener(dateFontListener);
        dateFontStandardRadio.setOnClickListener(dateFontListener);
        dateFontLargeRadio.setOnClickListener(dateFontListener);
        dateFontExtraLargeRadio.setOnClickListener(dateFontListener);
    }

    private void saveDateFontSize(int size) {
        int index = DateFontScale.clamp(size);
        checkDateFontRadio(index);
        applyDateFontPreview(index);
        ((SchedulingAssistantApp) requireActivity().getApplication()).updateDateFontSize(index);
    }

    private void checkDateFontRadio(int index) {
        switch (DateFontScale.clamp(index)) {
            case DateFontScale.SMALL:
                dateFontSmallRadio.setChecked(true);
                break;
            case DateFontScale.LARGE:
                dateFontLargeRadio.setChecked(true);
                break;
            case DateFontScale.EXTRA_LARGE:
                dateFontExtraLargeRadio.setChecked(true);
                break;
            default:
                dateFontStandardRadio.setChecked(true);
                break;
        }
    }

    private void applyDateFontPreview(int index) {
        if (dateFontPreview == null) return;
        DateFontScale.apply(dateFontPreview, DateFontScale.DATE_VALUE_BASE,
                DateFontScale.clamp(index), DateFontScale.DATE_VALUE_CAP);
    }

    /**
     * 加载用户设置
     */
    private void loadSettings() {
        new Thread(() -> {
            try {
                UserSettings settings = userSettingsDao.getUserSettings();
                if (settings == null) {
                    settings = new UserSettings();
                    userSettingsDao.insert(settings);
                }

                UserSettings finalSettings = settings;
                requireActivity().runOnUiThread(() -> reflectSettings(() -> {
                    // 设置通知状态
                    notificationSwitch.setChecked(finalSettings.isNotificationEnabled());
                    notificationTimeSlider.setValue(finalSettings.getNotificationAdvanceTime());
                    notificationTimeSlider.setEnabled(finalSettings.isNotificationEnabled());
                    syncSystemAlarmSwitch.setChecked(finalSettings.isSyncSystemAlarm());

                    // 设置主题状态
                    switch (finalSettings.getThemeMode()) {
                        case 1:
                            themeLightRadio.setChecked(true);
                            break;
                        case 2:
                            themeDarkRadio.setChecked(true);
                            break;
                        default:
                            themeSystemRadio.setChecked(true);
                            break;
                    }

                    // 设置语言状态
                    switch (finalSettings.getLanguageMode()) {
                        case 1:
                            languageChineseRadio.setChecked(true);
                            break;
                        case 2:
                            languageEnglishRadio.setChecked(true);
                            break;
                        default:
                            languageSystemRadio.setChecked(true);
                            break;
                    }
                }));
            } catch (Exception e) {
                Log.e(TAG, "Error loading settings", e);
            }
        }).start();
    }

    /** 用已保存的设置回显控件；回显同样会触发开关监听，但不是用户操作。 */
    private void reflectSettings(Runnable controls) {
        restoringSettings = true;
        try {
            controls.run();
        } finally {
            restoringSettings = false;
        }
    }

    /**
     * 保存通知设置
     *
     * @param enabled    通知是否启用
     * @param operation  这次写入对应的日志操作；重复写入同一目标状态时传 null，不重复记录
     */
    private void saveNotificationSettings(boolean enabled, @Nullable OperationLog.Operation operation) {
        if (!isAdded()) return;
        android.content.Context application = requireContext().getApplicationContext();
        new Thread(() -> {
            try {
                UserSettings settings = userSettingsDao.getUserSettings();
                if (settings != null) {
                    userSettingsDao.updateNotificationEnabled(settings.getId(), enabled);
                    if (operation != null) operation.success();
                } else if (operation != null) {
                    operation.finish(Outcome.BLOCKED, OperationLog.details().put("reason", "NOT_FOUND"));
                }
                NotificationService.refresh(application);
            } catch (Exception e) {
                if (operation != null) operation.fail(e);
                Log.e(TAG, "Error saving notification settings", e);
            }
        }).start();
    }

    /**
     * 保存通知提前时间
     * 
     * @param minutes 提前通知的分钟数
     */
    private void saveNotificationTime(int minutes) {
        saveNotificationTime(minutes, OperationLog.begin(Action.SETTING_CHANGE,
                OperationLog.details().put("setting", "ADVANCE_TIME")));
    }

    /**
     * 保存通知提前时间
     *
     * @param minutes    提前通知的分钟数
     * @param operation  这次写入对应的日志操作；重复提交的同一次调整传 null，不重复记录
     */
    private void saveNotificationTime(int minutes, @Nullable OperationLog.Operation operation) {
        android.content.Context application = requireContext().getApplicationContext();
        new Thread(() -> {
            try {
                UserSettings settings = userSettingsDao.getUserSettings();
                if (settings != null) {
                    userSettingsDao.updateNotificationAdvanceTime(settings.getId(), minutes);
                    if (operation != null) operation.success();
                    NotificationService.refresh(application);
                } else if (operation != null) {
                    operation.finish(Outcome.BLOCKED, OperationLog.details().put("reason", "NOT_FOUND"));
                }
            } catch (Exception e) {
                if (operation != null) operation.fail(e);
                Log.e(TAG, "Error saving notification time", e);
            }
        }).start();
    }

    private void requestNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU
                && androidx.core.content.ContextCompat.checkSelfPermission(requireContext(),
                        android.Manifest.permission.POST_NOTIFICATIONS)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            OperationLog.record(Action.PERMISSION_REQUEST, Outcome.STARTED, OperationLog.details()
                    .put("permission", "NOTIFICATION").put("source", "SETTINGS"));
            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS);
        }
    }

    /**
     * 保存主题设置并应用
     * 
     * @param themeMode 主题模式
     */
    private void saveThemeSettings(int themeMode) {
        ((SchedulingAssistantApp) requireActivity().getApplication()).updateThemeMode(themeMode);
    }

    /**
     * 保存语言设置并应用
     * 
     * @param languageMode 语言模式
     */
    private void saveLanguageSettings(int languageMode) {
        ((SchedulingAssistantApp) requireActivity().getApplication()).updateLanguageMode(languageMode);
    }

    /**
     * 保存系统闹钟同步设置
     *
     * @param enabled    是否启用系统闹钟同步
     * @param operation  这次写入对应的日志操作；回显传 null
     */
    private void saveSyncSystemAlarmSettings(boolean enabled, @Nullable OperationLog.Operation operation) {
        new Thread(() -> {
            try {
                UserSettings settings = userSettingsDao.getUserSettings();
                if (settings != null) {
                    userSettingsDao.updateSyncSystemAlarm(settings.getId(), enabled);
                    if (operation != null) operation.success();
                } else if (operation != null) {
                    operation.finish(Outcome.BLOCKED, OperationLog.details().put("reason", "NOT_FOUND"));
                }
            } catch (Exception e) {
                if (operation != null) operation.fail(e);
                Log.e(TAG, "Error saving sync system alarm settings", e);
            }
        }).start();
    }
}
