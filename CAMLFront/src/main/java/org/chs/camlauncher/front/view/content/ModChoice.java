package org.chs.camlauncher.front.view.content;

/**
 * 下拉框中的“全部/具体值”选项。
 */
public record ModChoice<T>(String label, T value) {
    @Override
    public String toString() {
        return label;
    }
}
