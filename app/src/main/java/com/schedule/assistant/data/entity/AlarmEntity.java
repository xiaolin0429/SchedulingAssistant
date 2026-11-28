package com.schedule.assistant.data.entity;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.PrimaryKey;
import com.google.gson.annotations.SerializedName;

/**
 * 闹钟实体类
 * 用于存储闹钟的基本信息
 */
@Entity(tableName = "alarms")
public class AlarmEntity {
    @PrimaryKey(autoGenerate = true)
    @SerializedName(value = "a", alternate = "id")
    private long id;

    @SerializedName(value = "b", alternate = "name")
    private String name; // 闹钟名称
    @SerializedName(value = "c", alternate = "timeInMillis")
    private long timeInMillis; // 闹钟时间（毫秒）
    @SerializedName(value = "d", alternate = "enabled")
    private boolean enabled; // 是否启用
    @SerializedName(value = "e", alternate = "repeat")
    private boolean repeat; // 是否重复
    @SerializedName(value = "f", alternate = "repeatDays")
    private int repeatDays; // 重复日期（位图：周日=1，周一=2，周二=4，以此类推）
    @SerializedName(value = "g", alternate = "soundUri")
    private String soundUri; // 铃声URI
    @SerializedName(value = "h", alternate = "vibrate")
    private boolean vibrate; // 是否震动
    @SerializedName(value = "i", alternate = "createTime")
    private long createTime; // 创建时间
    @SerializedName(value = "j", alternate = "updateTime")
    private long updateTime; // 更新时间
    @SerializedName(value = "k", alternate = "snoozeInterval")
    private int snoozeInterval; // 贪睡间隔（分钟）
    @SerializedName(value = "l", alternate = "maxSnoozeCount")
    private int maxSnoozeCount; // 最大贪睡次数

    public AlarmEntity() {
        this.createTime = System.currentTimeMillis();
        this.updateTime = System.currentTimeMillis();
        this.enabled = true;
        this.vibrate = true;
        this.snoozeInterval = 5; // 默认5分钟
        this.maxSnoozeCount = 3; // 默认3次
    }

    // Getters and Setters
    public long getId() {
        return id;
    }

    public void setId(long id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public long getTimeInMillis() {
        return timeInMillis;
    }

    public void setTimeInMillis(long timeInMillis) {
        this.timeInMillis = timeInMillis;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isRepeat() {
        return repeat;
    }

    public void setRepeat(boolean repeat) {
        this.repeat = repeat;
    }

    public int getRepeatDays() {
        return repeatDays;
    }

    public void setRepeatDays(int repeatDays) {
        this.repeatDays = repeatDays;
    }

    public String getSoundUri() {
        return soundUri;
    }

    public void setSoundUri(String soundUri) {
        this.soundUri = soundUri;
    }

    public boolean isVibrate() {
        return vibrate;
    }

    public void setVibrate(boolean vibrate) {
        this.vibrate = vibrate;
    }

    public long getCreateTime() {
        return createTime;
    }

    public void setCreateTime(long createTime) {
        this.createTime = createTime;
    }

    public long getUpdateTime() {
        return updateTime;
    }

    public void setUpdateTime(long updateTime) {
        this.updateTime = updateTime;
    }

    public int getSnoozeInterval() {
        return snoozeInterval;
    }

    public void setSnoozeInterval(int snoozeInterval) {
        this.snoozeInterval = snoozeInterval;
    }

    public int getMaxSnoozeCount() {
        return maxSnoozeCount;
    }

    public void setMaxSnoozeCount(int maxSnoozeCount) {
        this.maxSnoozeCount = maxSnoozeCount;
    }

    @NonNull
    @Override
    public String toString() {
        return "AlarmEntity{" +
                "id=" + id +
                ", name='" + name + '\'' +
                ", timeInMillis=" + timeInMillis +
                ", enabled=" + enabled +
                ", repeat=" + repeat +
                ", repeatDays=" + repeatDays +
                ", vibrate=" + vibrate +
                ", snoozeInterval=" + snoozeInterval +
                ", maxSnoozeCount=" + maxSnoozeCount +
                '}';
    }
}
