package org.chs.camlauncher.front.view.settings;

import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.PageLifecycle;
import org.chs.camlauncher.front.view.common.ViewSupport;
import org.chs.camlauncher.front.viewmodel.account.AccountViewModel;

/**
 * 设置页 → 账号：全局账号列表、第三方服务器登录与 authlib-injector 覆盖。
 *
 * <p>账号密码只在本次登录时使用：密码不落盘，accessToken 由后端加密保存。</p>
 */
public final class AccountSettingsView extends VBox implements PageLifecycle {
    private final AccountViewModel viewModel;
    private final Label statusLabel = ViewSupport.hintLabel();
    private final AccountListPanel accountListPanel;
    private final MicrosoftLoginPanel microsoftPanel;
    private final AccountLoginPanel loginPanel;
    private final InjectorSettingsPanel injectorPanel;
    private boolean disposed;

    public AccountSettingsView(AccountViewModel viewModel) {
        this.viewModel = viewModel;
        setMinWidth(0);
        setMaxWidth(Double.MAX_VALUE);
        getStyleClass().add("app-settings-content");

        loginPanel = new AccountLoginPanel(viewModel, this::showStatus, this::refreshAccounts);
        accountListPanel = new AccountListPanel(viewModel, statusLabel, this::showStatus,
                loginPanel::prepareRelogin, loginPanel::rebuildServerChoices);
        microsoftPanel = new MicrosoftLoginPanel(viewModel, accountListPanel::refresh);
        injectorPanel = new InjectorSettingsPanel(viewModel, this::showStatus);

        getChildren().addAll(accountListPanel, microsoftPanel, loginPanel, injectorPanel);
        accountListPanel.refresh();
    }

    /**
     * 重新加载账号列表，供设置页重新显示该子页时调用。
     */
    public void reload() {
        refreshAccounts();
    }

    @Override
    public void onShow() {
        reload();
    }

    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        accountListPanel.dispose();
        microsoftPanel.dispose();
        loginPanel.dispose();
        injectorPanel.dispose();
        viewModel.cancelLogins();
    }

    private void refreshAccounts() {
        if (!disposed && accountListPanel != null) {
            accountListPanel.refresh();
        }
    }

    private void showStatus(String message, boolean error) {
        statusLabel.setText(message == null ? "" : message);
        statusLabel.getStyleClass().removeAll("field-hint", "field-hint-error");
        statusLabel.getStyleClass().add(error ? "field-hint-error" : "field-hint");
    }
}
