package org.chs.camlauncher.backend.instance.name;

/**
 * 已校验的实例 ID。
 */
public record InstanceId(String value) {
    public InstanceId {
        value = InstanceNameRules.validate(value);
    }

    public static InstanceId of(String value) {
        return new InstanceId(value);
    }

    @Override
    public String toString() {
        return value;
    }
}
