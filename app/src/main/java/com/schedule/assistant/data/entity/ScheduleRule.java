package com.schedule.assistant.data.entity;

import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 可编辑的规则配置，班次值使用班次类型 ID，日期使用 ISO 格式。 */
public final class ScheduleRule {
    public enum Kind {
        @SerializedName("WEEK") WEEK,
        @SerializedName("CYCLE") CYCLE,
        @SerializedName("MONTH") MONTH
    }

    @SerializedName("id") public long id;
    @SerializedName("name") public String name = "";
    @SerializedName("kind") public Kind kind = Kind.CYCLE;
    @SerializedName("weekly") public Map<Integer, Long> weekly = new LinkedHashMap<>();
    @SerializedName("cycle") public List<Long> cycle = new ArrayList<>();
    @SerializedName("monthly") public Map<Integer, Long> monthly = new LinkedHashMap<>();
    @SerializedName("anchor") public String anchor;
    @SerializedName("validFrom") public String validFrom;
    @SerializedName("validTo") public String validTo;
    @SerializedName("restDays") public List<Integer> restDays = new ArrayList<>();
    @SerializedName("exceptions") public List<String> exceptions = new ArrayList<>();
}
