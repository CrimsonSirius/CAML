package org.chs.camlauncher.backend.download.source;

import java.net.URI;
import java.util.List;

/**
 * 下载来源。
 *
 * <p>{@link DownloadSourceSnapshot} 只冻结来源列表的结构与顺序，不会冻结实现内部状态。因此
 * 生产实现必须是线程安全的，并对同一原始 URI 提供稳定、无副作用的候选计算：相同输入应始终
 * 返回相同的候选序列。下载任务和计划可能在多个线程中重复调用 {@link #candidates(URI)}，
 * 实现不得依赖可变外部状态或产生每次调用不同的结果；来源切换应通过新的
 * {@link DownloadSourceSnapshot} 表达，而不是修改已有来源实例。</p>
 */
public interface DownloadSource {
    String name();

    List<URI> candidates(URI original);
}
