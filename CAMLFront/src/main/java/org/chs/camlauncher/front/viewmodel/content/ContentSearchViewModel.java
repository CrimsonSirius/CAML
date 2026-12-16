package org.chs.camlauncher.front.viewmodel.content;

import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import org.chs.camlauncher.backend.mod.model.ModContentType;
import org.chs.camlauncher.backend.mod.model.ModSearchPage;
import org.chs.camlauncher.backend.mod.model.ModSearchQuery;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.GenerationGuard;
import org.chs.camlauncher.front.viewmodel.download.DownloadsViewModel;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 内容搜索的分页、加载和最后一次查询状态。
 */
public final class ContentSearchViewModel {
    private final DownloadsViewModel downloads;
    private final ModContentType type;
    private final ObjectProperty<ModSearchPage> page = new SimpleObjectProperty<>();
    private final BooleanProperty loading = new SimpleBooleanProperty();
    private final StringProperty error = new SimpleStringProperty("");
    private ModSearchQuery lastQuery;
    private AsyncTaskHandle<ModSearchPage> loadTask;
    private final GenerationGuard loadGuard = new GenerationGuard();
    private final Map<Integer, String> pageCursors = new HashMap<>();
    private boolean disposed;

    public ContentSearchViewModel(DownloadsViewModel downloads, ModContentType type) {
        this.downloads = Objects.requireNonNull(downloads, "downloads");
        this.type = Objects.requireNonNull(type, "type");
    }

    public ModContentType type() {
        return type;
    }

    public AsyncTaskHandle<byte[]> loadModIcon(String iconUrl,
                                               Consumer<byte[]> onLoaded,
                                               Consumer<String> onError) {
        return downloads.loadModIcon(iconUrl, onLoaded, onError);
    }

    public AsyncTaskHandle<byte[]> retryModIcon(String iconUrl, long delayMillis,
                                                Consumer<byte[]> onLoaded,
                                                Consumer<String> onError) {
        return downloads.retryModIcon(iconUrl, delayMillis, onLoaded, onError);
    }

    public ObjectProperty<ModSearchPage> pageProperty() {
        return page;
    }

    public BooleanProperty loadingProperty() {
        return loading;
    }

    public StringProperty errorProperty() {
        return error;
    }

    public int pageIndex() {
        ModSearchPage current = page.get();
        return current == null ? 0 : current.pageIndex();
    }

    public boolean hasNext() {
        ModSearchPage current = page.get();
        return current != null && current.hasNext();
    }

    public void searchFirstPage(ModSearchQuery query) {
        lastQuery = Objects.requireNonNull(query, "query");
        pageCursors.clear();
        pageCursors.put(0, "");
        loadPage(withPage(query, 0, ""));
    }

    public void changePage(int delta) {
        if (delta == 0 || loading.get() || lastQuery == null) {
            return;
        }
        int target = lastQuery.pageIndex() + delta;
        if (target < 0 || (delta > 0 && !hasNext())) {
            return;
        }
        String cursor = target == 0 ? "" : pageCursors.getOrDefault(target, "");
        if (cursor.isBlank() && delta > 0 && page.get() != null) {
            cursor = page.get().nextCursor();
        }
        loadPage(withPage(lastQuery, target, cursor));
    }

    public void refresh() {
        if (lastQuery != null) {
            loadPage(lastQuery);
        }
    }

    private static ModSearchQuery withPage(ModSearchQuery query, int pageIndex, String cursor) {
        return new ModSearchQuery(query.text(), query.source(), query.gameVersion(),
                query.loader(), pageIndex, query.pageSize(), query.type(), cursor);
    }

    private void loadPage(ModSearchQuery query) {
        if (disposed || loading.get()) {
            return;
        }
        if (loadTask != null) {
            loadTask.cancel();
        }
        long currentGeneration = loadGuard.next();
        lastQuery = query;
        loading.set(true);
        error.set("");
        loadTask = downloads.searchMods(query,
                loaded -> {
                    if (disposed || !loadGuard.isCurrent(currentGeneration)) {
                        return;
                    }
                    loading.set(false);
                    pageCursors.put(loaded.pageIndex(), query.cursor());
                    page.set(loaded);
                },
                message -> {
                    if (disposed || !loadGuard.isCurrent(currentGeneration)) {
                        return;
                    }
                    loading.set(false);
                    error.set(message);
                });
    }

    public void dispose() {
        disposed = true;
        loadGuard.invalidate();
        if (loadTask != null) {
            loadTask.cancel();
            loadTask = null;
        }
    }
}
