package org.chs.camlauncher.front.viewmodel.account;

import javafx.application.Platform;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import org.chs.camlauncher.backend.auth.AccountSummary;
import org.chs.camlauncher.backend.auth.InstanceAccountMismatch;
import org.chs.camlauncher.backend.auth.microsoft.MicrosoftDeviceCode;
import org.chs.camlauncher.backend.auth.yggdrasil.AuthServerInfo;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.GenerationGuard;
import org.chs.camlauncher.front.text.UiText;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 账号页控制器：账号列表、第三方登录、默认账号与实例账号绑定。
 *
 * <p>网络与磁盘操作全部交给后端；这里只负责选择线程池并把结果切回 JavaFX 线程。</p>
 */
public class AccountViewModel {
    public static final String CUSTOM_SERVER_ROOT = "@custom";

    private final FrontendServices context;
    private List<AccountSummary> cachedAccounts = List.of();
    private final ReadOnlyObjectWrapper<List<AccountSummary>> accounts =
            new ReadOnlyObjectWrapper<>(this, "accounts", List.of());
    private final ReadOnlyStringWrapper defaultAccountId =
            new ReadOnlyStringWrapper(this, "defaultAccountId");
    private final ReadOnlyObjectWrapper<MicrosoftDeviceCode> microsoftDeviceCode =
            new ReadOnlyObjectWrapper<>(this, "microsoftDeviceCode");
    private final ReadOnlyBooleanWrapper microsoftLoginRunning =
            new ReadOnlyBooleanWrapper(this, "microsoftLoginRunning");
    private final ReadOnlyBooleanWrapper yggdrasilLoginRunning =
            new ReadOnlyBooleanWrapper(this, "yggdrasilLoginRunning");
    private final GenerationGuard refreshGuard = new GenerationGuard();
    private final GenerationGuard defaultAccountGuard = new GenerationGuard();
    private final GenerationGuard yggdrasilLoginGuard = new GenerationGuard();
    private final GenerationGuard microsoftLoginGuard = new GenerationGuard();
    private AsyncTaskHandle<AccountSummary> microsoftLoginTask;
    private AsyncTaskHandle<AccountSummary> yggdrasilLoginTask;

    public AccountViewModel(FrontendServices context) {
        this.context = Objects.requireNonNull(context, "context");
    }

    private static void run(Runnable action) {
        if (action != null) {
            action.run();
        }
    }

    /**
     * 最近一次成功加载的账号列表，供下拉框同步渲染。
     */
    public List<AccountSummary> cachedAccounts() {
        return cachedAccounts;
    }

    public ReadOnlyObjectProperty<List<AccountSummary>> accountsProperty() {
        return accounts.getReadOnlyProperty();
    }

    public ReadOnlyStringProperty defaultAccountIdProperty() {
        return defaultAccountId.getReadOnlyProperty();
    }

    public ReadOnlyObjectProperty<MicrosoftDeviceCode> microsoftDeviceCodeProperty() {
        return microsoftDeviceCode.getReadOnlyProperty();
    }

    public ReadOnlyBooleanProperty microsoftLoginRunningProperty() {
        return microsoftLoginRunning.getReadOnlyProperty();
    }

    public ReadOnlyBooleanProperty yggdrasilLoginRunningProperty() {
        return yggdrasilLoginRunning.getReadOnlyProperty();
    }

    public List<String> presetApiRoots() {
        try {
            return context.accounts().authServerPresets();
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    /**
     * 预设服务器地址 → 展示名；失败时退化为空表（下拉框仍显示地址）。
     */
    public Map<String, String> presetServerNames() {
        try {
            return context.accounts().authServerPresetNames();
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    public AsyncTaskHandle<List<AccountSummary>> loadAccounts(
            Consumer<List<AccountSummary>> onLoaded, Consumer<String> onError) {
        long generation = refreshGuard.next();
        return context.runSettings(UiText.tr("operation.loadAccounts"),
                () -> context.accounts().listAccounts(), accounts -> {
                    if (!refreshGuard.isCurrent(generation)) {
                        return;
                    }
                    applyAccounts(accounts);
                    if (onLoaded != null) {
                        onLoaded.accept(accounts);
                    }
                }, message -> {
                    if (refreshGuard.isCurrent(generation) && onError != null) {
                        onError.accept(message);
                    }
                });
    }

    /**
     * 刷新账号列表并同步默认账号。旧请求的结果由代次号丢弃，避免覆盖较新的页面状态。
     */
    public AsyncTaskHandle<List<AccountSummary>> refreshAccounts(Consumer<String> onError) {
        long generation = refreshGuard.next();
        return context.runSettings(UiText.tr("operation.loadAccounts"),
                () -> context.accounts().listAccounts(), loaded -> {
                    if (!refreshGuard.isCurrent(generation)) {
                        return;
                    }
                    applyAccounts(loaded);
                    long defaultGeneration = defaultAccountGuard.next();
                    context.runSettings(UiText.tr("operation.loadAccounts"),
                            () -> context.accounts().defaultAccount()
                                    .map(AccountSummary::id).orElse(null),
                            id -> {
                                if (refreshGuard.isCurrent(generation)
                                        && defaultAccountGuard.isCurrent(defaultGeneration)) {
                                    applyDefaultAccountId(id);
                                }
                            }, message -> {
                                if (refreshGuard.isCurrent(generation)
                                        && defaultAccountGuard.isCurrent(defaultGeneration)
                                        && onError != null) {
                                    onError.accept(message);
                                }
                            });
                }, message -> {
                    if (refreshGuard.isCurrent(generation) && onError != null) {
                        onError.accept(message);
                    }
                });
    }

    public AsyncTaskHandle<AccountSummary> loginYggdrasil(
            String apiRoot, String username, String password, boolean remember,
            Consumer<AccountSummary> onLoaded, Consumer<String> onError) {
        long generation = yggdrasilLoginGuard.next();
        yggdrasilLoginRunning.set(true);
        AsyncTaskHandle<AccountSummary> task = context.runMetadata(
                UiText.tr("operation.loginAccount"),
                () -> context.accounts().loginYggdrasil(apiRoot, username, password, remember),
                account -> {
                    if (!yggdrasilLoginGuard.isCurrent(generation)) {
                        return;
                    }
                    yggdrasilLoginRunning.set(false);
                    yggdrasilLoginTask = null;
                    if (onLoaded != null) {
                        onLoaded.accept(account);
                    }
                },
                message -> {
                    if (!yggdrasilLoginGuard.isCurrent(generation)) {
                        return;
                    }
                    yggdrasilLoginRunning.set(false);
                    yggdrasilLoginTask = null;
                    if (onError != null) {
                        onError.accept(message);
                    }
                });
        if (task.isCancelled()) {
            yggdrasilLoginRunning.set(false);
            yggdrasilLoginTask = null;
        } else {
            yggdrasilLoginTask = task;
        }
        return task;
    }

    /**
     * 启动微软设备码登录；设备码事件会切回 JavaFX 线程。
     */
    public AsyncTaskHandle<AccountSummary> loginMicrosoft(
            Consumer<MicrosoftDeviceCode> onDeviceCode,
            Consumer<AccountSummary> onLoaded, Consumer<String> onError) {
        long generation = microsoftLoginGuard.next();
        microsoftDeviceCode.set(null);
        microsoftLoginRunning.set(true);
        AsyncTaskHandle<AccountSummary> task = context.runMetadata(
                UiText.tr("operation.loginMicrosoftAccount"),
                () -> context.accounts().loginMicrosoft(code -> {
                    Platform.runLater(() -> {
                        if (!microsoftLoginGuard.isCurrent(generation)) {
                            return;
                        }
                        microsoftDeviceCode.set(code);
                        if (onDeviceCode != null) {
                            onDeviceCode.accept(code);
                        }
                    });
                }), account -> {
                    if (!microsoftLoginGuard.isCurrent(generation)) {
                        return;
                    }
                    microsoftLoginRunning.set(false);
                    microsoftDeviceCode.set(null);
                    microsoftLoginTask = null;
                    if (onLoaded != null) {
                        onLoaded.accept(account);
                    }
                }, message -> {
                    if (!microsoftLoginGuard.isCurrent(generation)) {
                        return;
                    }
                    microsoftLoginRunning.set(false);
                    microsoftLoginTask = null;
                    if (onError != null) {
                        onError.accept(message);
                    }
                });
        if (task.isCancelled()) {
            microsoftLoginRunning.set(false);
            microsoftLoginTask = null;
        } else {
            microsoftLoginTask = task;
        }
        return task;
    }

    public AsyncTaskHandle<AccountSummary> addOfflineAccount(
            String username, Consumer<AccountSummary> onLoaded, Consumer<String> onError) {
        return context.runSettings(UiText.tr("operation.addOfflineAccount"),
                () -> context.accounts().addOfflineAccount(username), onLoaded, onError);
    }

    public AsyncTaskHandle<AuthServerInfo> fetchAuthServer(
            String apiRoot, Consumer<AuthServerInfo> onLoaded, Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.fetchAuthServer"),
                () -> context.accounts().fetchAuthServer(apiRoot), onLoaded, onError);
    }

    public AsyncTaskHandle<String> loadDefaultAccountId(
            Consumer<String> onLoaded, Consumer<String> onError) {
        long generation = defaultAccountGuard.next();
        return context.runSettings(UiText.tr("operation.loadAccounts"),
                () -> context.accounts().defaultAccount().map(AccountSummary::id).orElse(null),
                id -> {
                    if (defaultAccountGuard.isCurrent(generation)) {
                        applyDefaultAccountId(id);
                        if (onLoaded != null) {
                            onLoaded.accept(id);
                        }
                    }
                }, onError);
    }

    public AsyncTaskHandle<Void> saveDefaultAccount(
            String accountId, Runnable onSaved, Consumer<String> onError) {
        return context.runSettings(UiText.tr("operation.saveDefaultAccount"), () -> {
            context.accounts().setDefaultAccountId(accountId);
            return null;
        }, ignored -> {
            defaultAccountGuard.invalidate();
            applyDefaultAccountId(accountId);
            run(onSaved);
        }, onError);
    }

    /**
     * 取消仍在进行的登录，并复位登录状态。供页面销毁时调用。
     */
    public void cancelLogins() {
        yggdrasilLoginGuard.invalidate();
        microsoftLoginGuard.invalidate();
        if (microsoftLoginTask != null) {
            microsoftLoginTask.cancel();
            microsoftLoginTask = null;
        }
        if (yggdrasilLoginTask != null) {
            yggdrasilLoginTask.cancel();
            yggdrasilLoginTask = null;
        }
        microsoftLoginRunning.set(false);
        yggdrasilLoginRunning.set(false);
        microsoftDeviceCode.set(null);
    }

    public AsyncTaskHandle<Void> removeAccount(
            String accountId, Runnable onRemoved, Consumer<String> onError) {
        return context.runSettings(UiText.tr("operation.removeAccount"), () -> {
            context.accounts().removeAccount(accountId);
            return null;
        }, ignored -> run(onRemoved), onError);
    }

    /**
     * 切换账号使用的角色；成功后回调新的账号摘要。
     */
    public AsyncTaskHandle<AccountSummary> switchProfile(
            String accountId, String profileId,
            Consumer<AccountSummary> onSwitched, Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.switchProfile"),
                () -> context.accounts().switchAccountProfile(accountId, profileId),
                onSwitched, onError);
    }

    public AsyncTaskHandle<String> loadInstanceAccount(
            Path gameDirectory, String instanceId,
            Consumer<String> onLoaded, Consumer<String> onError) {
        if (gameDirectory == null || instanceId == null) {
            return null;
        }
        return context.runSettings(UiText.tr("operation.loadInstanceAccount"),
                () -> context.accounts().instanceAccountId(gameDirectory, instanceId).orElse(null),
                onLoaded, onError);
    }

    public AsyncTaskHandle<Void> saveInstanceAccount(
            Path gameDirectory, String instanceId, String accountId,
            Runnable onSaved, Consumer<String> onError) {
        if (gameDirectory == null || instanceId == null) {
            return null;
        }
        return context.runSettings(UiText.tr("operation.saveInstanceAccount"), () -> {
            context.accounts().setInstanceAccountId(gameDirectory, instanceId, accountId);
            return null;
        }, ignored -> run(onSaved), onError);
    }

    /**
     * 检测“实例账号绑定留在旧游戏位置”的情况；没有问题时回调 null。
     */
    public AsyncTaskHandle<InstanceAccountMismatch> detectInstanceAccountMismatch(
            Path gameDirectory, List<String> instances,
            Consumer<InstanceAccountMismatch> onLoaded, Consumer<String> onError) {
        if (gameDirectory == null) {
            return null;
        }
        return context.runSettings(UiText.tr("operation.loadInstanceAccount"),
                () -> context.accounts().staleInstanceAccounts(gameDirectory, instances).orElse(null),
                onLoaded, onError);
    }

    /**
     * 把旧游戏位置下的实例账号绑定套用到当前目录。
     */
    public AsyncTaskHandle<Integer> reapplyInstanceAccounts(
            Path gameDirectory, List<String> instances,
            Consumer<Integer> onApplied, Consumer<String> onError) {
        if (gameDirectory == null) {
            return null;
        }
        return context.runSettings(UiText.tr("operation.saveInstanceAccount"),
                () -> context.accounts().reapplyInstanceAccounts(gameDirectory, instances),
                onApplied, onError);
    }

    public AsyncTaskHandle<Path> loadInjectorPath(
            Consumer<Path> onLoaded, Consumer<String> onError) {
        return context.runSettings(UiText.tr("operation.loadAccounts"),
                () -> context.accounts().authlibInjectorPath().orElse(null),
                onLoaded, onError);
    }

    public AsyncTaskHandle<Void> saveInjectorPath(
            Path jar, Runnable onSaved, Consumer<String> onError) {
        return context.runSettings(UiText.tr("operation.saveInjectorPath"), () -> {
            context.accounts().setAuthlibInjectorPath(jar);
            return null;
        }, ignored -> run(onSaved), onError);
    }

    private void applyAccounts(List<AccountSummary> loaded) {
        cachedAccounts = loaded == null ? List.of() : List.copyOf(loaded);
        accounts.set(cachedAccounts);
    }

    private void applyDefaultAccountId(String id) {
        defaultAccountId.set(id == null ? "" : id);
    }

    /**
     * 校验离线用户名；合法时返回 {@code null}，否则返回文案键。
     */
    public static String validateOfflineUsername(String username) {
        return username == null || username.trim().isEmpty()
                ? "account.error.usernameRequired"
                : null;
    }

    /**
     * 把登录表单解析为后端参数，并返回第一条校验错误。
     */
    public static LoginInput validateLogin(String selectedServer, String customServer,
                                           String username, String password) {
        String apiRoot = resolveApiRoot(selectedServer, customServer);
        String normalizedUsername = username == null ? "" : username.trim();
        String normalizedPassword = password == null ? "" : password;
        if (apiRoot.isEmpty()) {
            return new LoginInput(apiRoot, normalizedUsername, normalizedPassword,
                    "account.error.serverRequired");
        }
        if (normalizedUsername.isEmpty()) {
            return new LoginInput(apiRoot, normalizedUsername, normalizedPassword,
                    "account.error.usernameRequired");
        }
        if (normalizedPassword.isEmpty()) {
            return new LoginInput(apiRoot, normalizedUsername, normalizedPassword,
                    "account.error.passwordRequired");
        }
        return new LoginInput(apiRoot, normalizedUsername, normalizedPassword, null);
    }

    public static String resolveApiRoot(String selectedServer, String customServer) {
        if (selectedServer == null) {
            return "";
        }
        if (CUSTOM_SERVER_ROOT.equals(selectedServer)) {
            return customServer == null ? "" : customServer.trim();
        }
        return selectedServer;
    }

    public static boolean isPresetApiRoot(String apiRoot, List<String> presets) {
        return apiRoot != null && presets != null && presets.contains(apiRoot);
    }

    public record LoginInput(String apiRoot, String username, String password, String errorKey) {
    }
}
