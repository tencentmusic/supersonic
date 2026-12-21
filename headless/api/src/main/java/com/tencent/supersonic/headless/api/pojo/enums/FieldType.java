package com.tencent.supersonic.headless.api.pojo.enums;

import com.google.gson.annotations.SerializedName;

public enum FieldType {
    primary_key, foreign_key, @SerializedName(value = "partition_time", alternate = {"data_time"})
    partition_time, time, @SerializedName(value = "categorical", alternate = {"dimension"})
    categorical, measure;
}
